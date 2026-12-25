package cz.courierledger.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.RouteMoneyInput
import cz.courierledger.domain.ReconciliationResult
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import cz.courierledger.domain.ReportSnapshot
import java.time.YearMonth
import java.time.LocalDate

data class RouteUiSummary(
    val route: RouteEntity,
    val clients: Int,
    val factualOrders: Int,
    val mergedGroups: Int,
    val tipsHellers: Long,
    val baseHellers: Long,
    val regionBonusHellers: Long,
    val grossHellers: Long
)

data class MainUiState(
    val activeShift: ShiftEntity? = null,
    val displayShift: ShiftEntity? = null,
    val activeRoutes: List<RouteEntity> = emptyList(),
    val routeSummaries: List<RouteUiSummary> = emptyList(),
    val calendar: List<CalendarEntryEntity> = emptyList(),
    val notifications: List<AppNotificationEntity> = emptyList(),
    val lastReconciliation: ReconciliationResult? = null,
    val error: String? = null
) {
    val completedRings: Int get() = activeRoutes.sumOf { EarningsCalculator.rings(it.routeType) }
    val factualOrders: Int get() = routeSummaries.sumOf { it.factualOrders }
    val tipsHellers: Long get() = routeSummaries.sumOf { it.tipsHellers }
    val routeGrossHellers: Long get() = routeSummaries.sumOf { it.grossHellers }
}

internal class ReportsState(val data: ReportSnapshot? = null, val error: String? = null) {
    val today: LocalDate = LocalDate.now()
    private val month = YearMonth.from(today)
    private val week = today.minusDays(today.dayOfWeek.value - 1L)
    private val periods = if (data == null) emptyMap() else listOf(
        month.atDay(1) to month.atEndOfMonth(), week to week.plusDays(6), today to today, null to null
    ).associateWith { data.period(it.first, it.second) }

    fun period(from: LocalDate?, to: LocalDate?) = periods[from to to] ?: data?.period(from, to)
}

class MainViewModel(private val repo: CourierRepository) : ViewModel() {
    // Warm the default tabs while the courier is on the home screen. Refresh the
    // running shift clock once per minute without re-querying the database.
    internal val reports = combine(repo.reports(), flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }) { data, _ -> ReportsState(data) }
        .retryWhen { _, attempt ->
            emit(ReportsState(error = "Не удалось открыть отчёты. Повторяем загрузку…"))
            delay(5000L)
            attempt < 2
        }
        .catch { emit(ReportsState(error = "Не удалось прочитать данные отчёта. Перезапусти приложение.")) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReportsState())

    // Retain unfinished edits across rotation without putting addresses or tips in a Bundle.
    // The Room observer may emit a temporary null while the new Activity subscribes.
    private var inputShift = -1L
    private var preparing: TripInput? = null
    private var reviewing: Pair<String, TripInput>? = null

    internal fun tripInput(shiftId: Long, warehouse: Warehouse, draft: TripDraft?): TripInput {
        if (inputShift != shiftId) {
            inputShift = shiftId
            preparing = null
            reviewing = null
        }
        if (draft == null || draft.shiftId != shiftId)
            return preparing ?: TripInput(warehouse, null).also { preparing = it }
        if (draft.startedAt == 0L) {
            return preparing?.takeIf { it.planToken == draft.token }
                ?: TripInput(warehouse, draft).also { preparing = it }
        }
        preparing = null
        return reviewing?.takeIf { it.first == draft.token }?.second
            ?: TripInput(warehouse, draft).also { reviewing = draft.token to it }
    }

    private val error = MutableStateFlow<String?>(null)
    private val lastReconciliation = MutableStateFlow<ReconciliationResult?>(null)

    private val shifts: Flow<List<ShiftEntity>> = repo.dao.observeShifts()

    private val displayShift: Flow<ShiftEntity?> = combine(repo.activeShift, shifts) { active, all ->
        active ?: all.firstOrNull { it.date == LocalDate.now().toString() } ?: all.firstOrNull()
    }.distinctUntilChangedBy { it?.id }

    private val activeRoutes: Flow<List<RouteEntity>> = displayShift.flatMapLatest { shift ->
        if (shift == null) flowOf(emptyList()) else repo.dao.observeRoutesForShift(shift.id)
    }

    private val activeOrders: Flow<List<OrderEntity>> = displayShift.flatMapLatest { shift ->
        if (shift == null) flowOf(emptyList()) else repo.dao.observeOrdersForShift(shift.id)
    }

    private val routeSummaries: Flow<List<RouteUiSummary>> = combine(activeRoutes, activeOrders, repo.dao.observeRatesRevision()) { routes, orders, _ -> routes to orders }
        .mapLatest { (routes, orders) ->
            routes.map { route ->
                // DAO queries are the single source of truth for deletion + merge semantics.
                // `orders` remains part of combine only to make Room changes instantly reactive.
                val factual = repo.dao.factualOrderCount(route.id)
                val clients = repo.dao.rawOrderCount(route.id)
                val tips = repo.dao.tipsForRoute(route.id)
                val activeGroups = repo.dao.activeMergeGroups(route.id).size
                val rateRule = repo.dao.rateFor(route.routeDate)
                val result = EarningsCalculator.route(
                    RouteMoneyInput(
                        date = LocalDate.parse(route.routeDate),
                        type = route.routeType,
                        factualOrders = factual,
                        tipsHellers = tips,
                        weekdayRateHellers = rateRule?.mondayThursdayHellers ?: 5_000,
                        weekendRateHellers = rateRule?.fridaySundayHellers ?: 8_000
                    )
                )
                RouteUiSummary(
                    route = route,
                    clients = clients,
                    factualOrders = factual,
                    mergedGroups = activeGroups,
                    tipsHellers = tips,
                    baseHellers = result.base.hellers,
                    regionBonusHellers = result.regionBonus.hellers,
                    grossHellers = result.gross.hellers
                )
            }
        }

    private val shiftPair: Flow<Pair<ShiftEntity?, ShiftEntity?>> = combine(repo.activeShift, displayShift) { active, shown -> active to shown }

    private val coreState: Flow<MainUiState> = combine(
        shiftPair,
        activeRoutes,
        routeSummaries,
        repo.calendar,
        repo.notifications
    ) { shiftsPair, routes, summaries, calendar, notifications ->
        MainUiState(activeShift = shiftsPair.first, displayShift = shiftsPair.second, activeRoutes = routes, routeSummaries = summaries, calendar = calendar, notifications = notifications)
    }

    val state: StateFlow<MainUiState> = combine(coreState, error, lastReconciliation) { core, currentError, reconciliation ->
        core.copy(error = currentError, lastReconciliation = reconciliation)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MainUiState())

    fun startShift() = launch {
        lastReconciliation.value = null
        repo.startShift(LocalDate.now())
    }

    fun updatePlan(plannedRings: Int) = launch { repo.updateActiveShiftPlan(plannedRings) }

    fun closeShift(comment: String?) = launch {
        val shift = state.value.activeShift ?: return@launch
        lastReconciliation.value = repo.closeShift(shift.id, comment)
    }

    fun dismissNotification(id: Long) = launch { repo.dismissNotification(id) }

    fun clearError() { error.value = null }

    private fun launch(block: suspend () -> Unit) = viewModelScope.launch {
        runCatching { block() }.onFailure { error.value = it.message ?: "Неизвестная ошибка" }
    }

    class Factory(private val repo: CourierRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(repo) as T
    }
}
