package cz.courierledger.domain

import cz.courierledger.db.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs

internal fun buildHistory(
    shifts: List<ShiftEntity>, rows: List<RouteTotals>, ratesByPriority: List<RateRuleEntity>
): List<ShiftHistorySummary> {
    val byShift = rows.groupBy { it.route.shiftId }
    val rates = rows.map { it.route.routeDate }.distinct().associateWith { date ->
        ratesByPriority.firstOrNull { it.startDate <= date && date <= it.endDate }
    }
    return shifts.map { shift ->
        val routes = byShift[shift.id].orEmpty().map { row ->
            val route = row.route
            val rule = rates[route.routeDate]
            val amount = EarningsCalculator.route(RouteMoneyInput(
                LocalDate.parse(route.routeDate), route.routeType, row.factual, row.tips,
                rule?.mondayThursdayHellers ?: 5000L, rule?.fridaySundayHellers ?: 8000L
            ))
            RouteHistorySummary(route, row.clients, row.factual, row.activeGroups, row.tips,
                amount.base.hellers, amount.regionBonus.hellers, amount.gross.hellers)
        }
        ShiftHistorySummary(shift, routes, shift.plannedRings,
            routes.sumOf { EarningsCalculator.rings(it.route.routeType) }, routes.sumOf { it.clients },
            routes.sumOf { it.factualOrders }, routes.sumOf { it.tipsHellers }, routes.sumOf { it.grossHellers })
    }
}

internal data class PeriodReport(
    val statistics: PeriodStatistics,
    val money: PeriodMoneyResult,
    val analytics: AnalyticsOverview
)

// Only summaries and one maximum tip per route survive in memory, never the full customer list.
// Dates are ISO local days. Shift earnings use the shift date, tip records the delivery date.
internal class ReportSnapshot(
    val history: List<ShiftHistorySummary>,
    val snapshots: List<StatisticsSnapshotEntity>,
    private val tips: List<RouteTip>,
    private val financial: List<FinancialEntryEntity>,
    private val advances: List<AdvanceEntity>,
    private val fuel: List<FuelExpenseEntity>
) {
    private val routes = history.flatMap { it.routes }
    val comparison: StatisticsSnapshotComparison = compare()

    // A manually recorded payment can predate the first tracked route.
    internal fun firstEntryDate(field: String, dates: ClosedRange<String>): String? {
        if (field != "bonuses" && field != "penalties" && field != "earnings") return null
        return financial.asSequence().filter { entry ->
            entry.date in dates && when (field) {
                "bonuses" -> entry.type == FinancialType.BONUS || entry.type == FinancialType.COMPENSATION
                "penalties" -> entry.type == FinancialType.PENALTY
                else -> true
            }
        }.minOfOrNull { it.date }
    }

    private fun compare(): StatisticsSnapshotComparison {
        val current = snapshots.firstOrNull()
        val previous = snapshots.getOrNull(1)
        if (previous == null || current == null) return StatisticsSnapshotComparison(null, current, null, null, null)
        val selected = routes.filter { it.route.finishedAt?.let { t -> t in previous.capturedAt..current.capturedAt } == true }
        val count = selected.sumOf { it.factualOrders }
        val amount = selected.sumOf { it.tipsHellers }
        val delta = current.cumulativeOrders - previous.cumulativeOrders
        val change = previous.cumulativeTipsHellers?.let { current.cumulativeTipsHellers?.minus(it) }
        return StatisticsSnapshotComparison(previous, current, delta, count, delta == count, change,
            change?.let { amount }, change?.let { it == amount })
    }

    fun period(from: LocalDate?, to: LocalDate?): PeriodReport {
        val first = from?.toString() ?: ""
        val last = to?.toString() ?: "9999-12-31"
        val shifts = history.filter { it.shift.date in first..last }
        val stats = periodTotals(shifts, from, to)
        val money = money(stats.grossHellers, from ?: shifts.lastOrNull()?.let { LocalDate.parse(it.shift.date) },
            to ?: shifts.firstOrNull()?.let { LocalDate.parse(it.shift.date) })
        val deliveries = routes.filter { it.clients > 0 && it.route.routeDate in first..last }
        val ids = deliveries.mapTo(HashSet()) { it.route.id }
        val best = tips.asSequence().filter { it.routeId in ids }.maxByOrNull { it.amount }
        val days = deliveries.groupBy { it.route.routeDate }.mapValues { (_, rows) -> rows.sumOf { it.tipsHellers } }
        val months = days.entries.groupBy { it.key.take(7) }.mapValues { (_, rows) -> rows.sumOf { it.value } }
        val day = days.maxByOrNull { it.value }
        val month = months.maxByOrNull { it.value }
        return PeriodReport(stats, money, AnalyticsOverview(
            shifts.maxByOrNull { it.grossHellers }, shifts.minByOrNull { it.grossHellers },
            shifts.maxByOrNull { it.workedMillis }, shifts.minByOrNull { it.workedMillis },
            shifts.maxByOrNull { it.factualOrders }, shifts.minByOrNull { it.factualOrders },
            best?.let { listOf(it.firstName, it.lastName).filter(String::isNotBlank).joinToString(" ").ifBlank { "Без имени" } },
            best?.amount ?: 0L, day?.key, day?.value ?: 0L, month?.key, month?.value ?: 0L
        ))
    }

    private fun money(gross: Long, from: LocalDate?, to: LocalDate?): PeriodMoneyResult {
        if (from == null || to == null)
            return PeriodMoneyResult(Money(gross), Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO)
        val range = from.toString()..to.toString()
        val entries = financial.filter { it.date in range }
        val bonuses = entries.filter { it.type == FinancialType.BONUS || it.type == FinancialType.COMPENSATION }
            .sumOf { it.amountHellers }
        val penalties = entries.filter { it.type == FinancialType.PENALTY }.sumOf { abs(it.amountHellers) }
        val paid = advances.filter { it.date in range }.sumOf { it.amountHellers }
        val historicalFuel = fuel.sumOf { entry ->
            val month = YearMonth.parse(entry.month)
            val start = maxOf(from, month.atDay(1))
            val end = minOf(to, month.atEndOfMonth())
            val days = (ChronoUnit.DAYS.between(start, end) + 1).coerceAtLeast(0)
            entry.amountHellers * days / month.lengthOfMonth()
        }
        return PeriodMoneyResult(Money(gross), Money(bonuses), Money.ZERO, Money(penalties), Money(historicalFuel), Money(paid))
    }
}

internal fun periodTotals(histories: List<ShiftHistorySummary>, from: LocalDate?, to: LocalDate?): PeriodStatistics {
    val routes = histories.flatMap { it.routes }
    return PeriodStatistics(
        fromDate = from?.toString(),
        toDate = to?.toString(),
        shifts = histories.size,
        factualOrders = histories.sumOf { it.factualOrders },
        clients = histories.sumOf { it.clients },
        rings = histories.sumOf { it.completedRings },
        ot = routes.count { it.route.routeType == RouteType.OT },
        region = routes.count { it.route.routeType == RouteType.REGION },
        express = routes.count { it.route.routeType == RouteType.EXPRESS },
        baseHellers = routes.sumOf { it.baseHellers },
        regionBonusHellers = routes.sumOf { it.regionBonusHellers },
        tipsHellers = histories.sumOf { it.tipsHellers },
        grossHellers = histories.sumOf { it.grossHellers },
        workedMillis = histories.sumOf { it.workedMillis }
    )
}

