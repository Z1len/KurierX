package cz.courierledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import cz.courierledger.db.TripDraft
import cz.courierledger.db.Warehouse
import cz.courierledger.trips.TripStore
import cz.courierledger.trips.preparing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect

internal data class BoundTrip(val input: TripInput, val active: TripDraft?)

/** Only bind after a real read. A plan and an active trip can share the same token. */
internal class TripInputs {
    private var shift = -1L
    private var visible: BoundTrip? = null
    var interrupted: TripInput? = null
        private set

    fun bind(shiftId: Long, warehouse: Warehouse, row: TripDraft?): BoundTrip {
        require(row == null || row.shiftId == shiftId)
        if (shift != shiftId) {
            shift = shiftId
            interrupted = null
            visible = null
        }
        val last = visible
        val scan = last?.takeIf { it.active == null }?.input
        // An external change can invalidate a pending edit. Keep a distinct unsaved
        // list available without writing over the trip currently on the phone.
        if (row != null && scan != null && scan.hasPlan && row.token != scan.planToken &&
            (TripStore.decode(row) != scan.rows || TripStore.remainingKm(row) != scan.remainingKm ||
                row.expected != scan.snapshot(shiftId).expected)) interrupted = scan
        val active = row?.takeUnless { it.preparing }
        val input = when {
            active != null -> last?.takeIf { it.active?.token == active.token &&
                it.active?.startedAt == active.startedAt }?.input
            row != null -> scan?.takeIf { it.planToken == row.token }
            else -> scan
        } ?: TripInput(warehouse, row)
        return BoundTrip(input, active).also { visible = it }
    }

    fun resolveInterruption(restore: Boolean) {
        val other = interrupted ?: return
        val shown = visible ?: return
        if (shown.active != null || shown.input.hasPlan) return
        if (restore) with(shown.input) {
            warehouse = other.warehouse
            type = other.type
            count = other.count
            remainingKm = other.remainingKm
            mileageEdited = other.mileageEdited
            rows = other.rows
            inList = other.inList
        }
        interrupted = null
    }
}

private data class LoadedDraft(val row: TripDraft?)

/** One binding for home, scanner and route. Never turn a pending read into an empty scan. */
@Composable
internal fun rememberTripBinding(store: TripStore, inputs: TripInputs, shiftId: Long, warehouse: Warehouse): BoundTrip? {
    // Retry an interrupted mileage write even when the previous shift was already closed.
    LaunchedEffect(store) { store.syncMileage() }
    if (shiftId < 0L) return remember(warehouse) { BoundTrip(TripInput(warehouse, null), null) }
    var loaded by remember(store, shiftId) { mutableStateOf<LoadedDraft?>(null) }
    var readFailed by remember(store, shiftId) { mutableStateOf(false) }
    var attempt by remember(store, shiftId) { mutableIntStateOf(0) }
    LifecycleStartEffect(store, shiftId) {
        store.refresh()
        onStopOrDispose { }
    }
    LaunchedEffect(store, shiftId, attempt) {
        try {
            store.observe(shiftId).collect { loaded = LoadedDraft(it) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { readFailed = true }
    }
    val ready = loaded
    if (ready == null || readFailed) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (readFailed) Column(Modifier.padding(20.dp)) {
                Text("Не удалось открыть сохранённую трассу. Данные не удалены.")
                Button(onClick = { readFailed = false; loaded = null; attempt++ }) { Text("Загрузить ещё раз") }
            } else CircularProgressIndicator()
        }
        return null
    }
    val row = ready.row
    val binding = remember(inputs, shiftId, row?.token, row?.startedAt, warehouse) {
        inputs.bind(shiftId, warehouse, row)
    }
    val input = binding.input
    val active = binding.active
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(active?.token, input) {
        if (active != null) WarehouseService.advanced.collect { advance ->
            if (advance != null && advance.first == active.token && advance.second == input.selected + 1 &&
                !input.history && advance.second in input.rows.indices &&
                ArrivalState(appContext,active.token).prefs.getString("manual_stop_token",null) != active.token)
                input.selected = advance.second
        }
    }
    LaunchedEffect(store, shiftId, input) {
        if (active == null) {
            snapshotFlow { input.snapshot(shiftId) }.collect { plan ->
                try { input.persistenceError = !input.persist(store, plan) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { input.persistenceError = true }
            }
        } else {
            snapshotFlow { Triple(input.rows, input.selected, input.history) }.collect { (rows, selected, reviewing) ->
                try {
                    store.rememberReview(active, rows, selected, reviewing)
                    input.persistenceError = false
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { input.persistenceError = true }
            }
        }
    }

    inputs.interrupted?.let { other ->
        val canRestore = row == null && !input.hasPlan
        var acknowledged by remember(input, other, canRestore) { mutableStateOf(false) }
        if (!acknowledged && !canRestore) AlertDialog(
            onDismissRequest = { acknowledged = true },
            title = { Text("Открыта сохранённая трасса") },
            text = { Text("В смене уже есть трасса. Другой план остался в памяти. После закрытия или удаления текущей трассы его можно вернуть. Пока не закрывай приложение.") },
            confirmButton = { TextButton(onClick = { acknowledged = true }) { Text("Посмотреть") } })
        if (!acknowledged && canRestore) AlertDialog(
            onDismissRequest = {},
            title = { Text("Вернуть второй план?") },
            text = { Text(buildString {
                append("Заказы · ${other.rows.size} / ${other.count.ifEmpty { "—" }}")
                other.remainingKm?.let { append("\nКилометраж · ${formatRouteKm(it)} км") }
                other.rows.firstOrNull()?.let { append("\nПервый адрес — ${it.address}") }
            }) },
            confirmButton = { TextButton(onClick = { inputs.resolveInterruption(true); acknowledged = true }) { Text("Вернуть") } },
            dismissButton = { TextButton(onClick = { inputs.resolveInterruption(false); acknowledged = true }) { Text("Удалить список") } })
    }
    return binding
}
