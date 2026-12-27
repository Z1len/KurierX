package cz.courierledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.rememberLazyListState
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.RouteMoneyInput
import cz.courierledger.fuel.Warehouses
import cz.courierledger.addresses.rememberRouteHints
import cz.courierledger.addresses.AddressHints
import cz.courierledger.addresses.AddressStore
import cz.courierledger.addresses.currentUid
import java.time.LocalDate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.Money
import cz.courierledger.trips.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.math.BigDecimal

private class MarkTransferFailure(cause: Throwable) : Exception(cause)

internal fun formatRouteKm(km: Double): String =
    BigDecimal.valueOf(km).stripTrailingZeros().toPlainString().replace('.', ',')

internal class TripInput(private val defaultWarehouse: Warehouse, draft: TripDraft?) {
    val activeDraft = draft?.takeUnless { it.preparing }
    val token = draft?.token
    private val departed = draft != null && !draft.preparing
    var planToken by mutableStateOf(draft?.token ?: UUID.randomUUID().toString())
        private set
    private val writes = Mutex()
    private var promoted = false
    private var correctionRevision = 0L
    var editClients by mutableStateOf(false)
    var remainingKm by mutableStateOf(draft?.let(TripStore::remainingKm))
    var mileageEdited by mutableStateOf(draft?.let(TripStore::mileageEdited) ?: false)
    var count by mutableStateOf(draft?.expected?.takeIf { it > 0 }?.toString().orEmpty())
    var type by mutableStateOf(draft?.routeType ?: RouteType.OT)
    var warehouse by mutableStateOf(draft?.warehouse ?: defaultWarehouse)
    var rows by mutableStateOf(draft?.let(TripStore::decode).orEmpty())
    var history by mutableStateOf(draft?.let(TripStore::reviewing) ?: false)
    var persistenceError by mutableStateOf(false)
    var inList by mutableStateOf(draft != null && draft.expected > 0 && rows.isNotEmpty())
    var selected by mutableIntStateOf(draft?.let(TripStore::selected) ?: 0)
    val hasPlan get() = rows.isNotEmpty() || (count.toIntOrNull() ?: 0) in 1..999 || remainingKm != null

    fun applyDashboard(orders: Int, km: Double?) {
        // A confirmed change of plan invalidates the previous OCR reading.
        // Rechecking the same plan with a cropped frame must not erase a good value.
        if (!mileageEdited && (km != null || count.toIntOrNull() != orders)) remainingKm = km
        count = orders.toString()
    }

    fun snapshot(shiftId: Long) = ScanPlan(shiftId, planToken, type, warehouse,
        count.toIntOrNull() ?: 0, rows, remainingKm, correctionRevision, mileageEdited)

    suspend fun persist(store: TripStore, plan: ScanPlan): Boolean = writes.withLock {
        if (promoted || plan.token != planToken || plan.correctionRevision != correctionRevision) true
        else store.savePlan(plan)
    }

    suspend fun correctAddress(store: TripStore, shiftId: Long, draft: TripDraft?, before: List<Stop>,
                               index: Int, edited: Stop, moveMarks: suspend () -> Unit) = writes.withLock {
        if (promoted || departed != (draft != null) || rows != before) throw DraftChanged()
        val updated = before.correctedStop(index, edited)
        if (draft != null) RouteCheck.validate(updated, draft.expected, false)
        // Rotation should not interrupt the write after moving encrypted notes.
        withContext(NonCancellable) {
            if (draft == null) {
                if (!store.savePlan(snapshot(shiftId).copy(rows = updated), moveMarks)) throw DraftChanged()
                // Invalidate queued snapshots from before this explicit correction.
                correctionRevision++
            } else {
                store.correctStop(draft, before, index, edited, selected, history, moveMarks)
            }
            rows = updated
            persistenceError = false
        }
    }

    suspend fun depart(store: TripStore, shiftId: Long) = writes.withLock {
        // Serialize the last OCR snapshot with departure. Never queue another
        // write from the old scanner after the trip has been closed.
        if (promoted) {
            store.refresh()
            return@withLock
        }
        check(!departed)
        val current = snapshot(shiftId)
        withContext(NonCancellable) {
            store.start(shiftId, current.type, current.warehouse, current.expected, current.rows, current.token,
                current.remainingKm, current.mileageEdited)
            promoted = true
        }
    }

    suspend fun confirmDay(store: TripStore, shiftId: Long, runs: List<DayRun>) = writes.withLock {
        if (promoted || departed) throw DraftChanged()
        withContext(NonCancellable) {
            store.confirmHistory(snapshot(shiftId),runs)
            promoted=true
            rows=emptyList()
            count=""
            remainingKm=null
            history=false
            inList=false
        }
    }

    suspend fun discardPlan(store: TripStore, shiftId: Long) = writes.withLock {
        // A rotation after the database commit must not let the retained ViewModel
        // restore a just-deleted plan on the next subscription.
        withContext(NonCancellable) {
            store.discardPlan(shiftId, planToken)
            // Invalidate queued snapshots before resetting the form.
            planToken = UUID.randomUUID().toString()
            rows = emptyList()
            count = ""
            remainingKm = null
            mileageEdited = false
            type = RouteType.OT
            warehouse = defaultWarehouse
            inList = false
            selected = 0
            history = false
            editClients = false
            persistenceError = false
        }
    }

    fun moveStop(from: Int, to: Int) {
        if (history || departed) return
        rows = rows.moveOrder(from, to)
    }
}

@Composable
private fun PlannedMileage(input: TripInput) {
    val km = input.remainingKm
    var edit by remember(input) { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(when {
                km == null -> "Километраж трассы"
                input.mileageEdited -> "Введено вручную"
                else -> "Остаток по Rohlík"
            }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (km != null) Text("${formatRouteKm(km)} км", color = Color(0xff5fe0b0),
                fontSize = 24.sp, fontWeight = FontWeight.Bold)
            else Text("Можно пропустить", style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = { edit = km?.let(::formatRouteKm).orEmpty() }) {
            Text(if (km == null) "Добавить км" else "Изменить")
        }
    }
    edit?.let { value ->
        MileageInputDialog(title = "Километраж до выезда", value = value, onValue = { edit = it },
            onDismiss = { edit = null },
            onSave = {
                input.remainingKm = it
                input.mileageEdited = true
                edit = null
            },
            onClear = if (km == null) null else ({
                input.remainingKm = null
                input.mileageEdited = false
                edit = null
            }))
    }
}

@Composable
internal fun TripScreen(repo: CourierRepository, shift: ShiftEntity?, draft: TripDraft?, input: TripInput,
                       onFuel: (String) -> Unit, onHome: () -> Unit, routeNo: Int,
                       routeScroll: RouteScroll = rememberRouteScroll()) {
    val clockContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val clock = remember(clockContext) { ShiftClock(clockContext) }
    if (shift!=null && draft==null && clock.simple(shift.id)) {
        DayReview(repo,shift,input,onHome)
        return
    }
    val scope = rememberCoroutineScope()
    var scanning by remember(input) { mutableStateOf(false) }
    var error by remember(input) { mutableStateOf<String?>(null) }
    var confirmDiscard by remember(input) { mutableStateOf(false) }
    var saving by remember(input) { mutableStateOf(false) }
    var editing by remember(input) { mutableStateOf<Int?>(null) }
    val list = rememberLazyListState()
    var filter by remember(input, input.history) { mutableIntStateOf(0) }
    var historyReady by remember(input) { mutableStateOf(false) }
    var earlier by remember(input) { mutableStateOf(emptySet<String>()) }
    var rate by remember(input) { mutableStateOf<RateRuleEntity?>(null) }
    LaunchedEffect(input, shift?.id) {
        if (shift != null && draft != null) {
            try {
                rate = repo.dao.rateFor(shift.date)
                earlier = repo.dao.dayOrders(shift.date).map { AddressHints.canonical(it.rawAddress) }.toSet()
                historyReady = true
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { error = "Не удалось загрузить журнал. Открой трассу заново." }
        }
    }
    val expected = input.count.toIntOrNull() ?: 0
    val rows = input.rows
    val history = input.history
    val inList = input.inList
    val repeats = remember(rows) { RouteCheck.repeats(rows) }
    LaunchedEffect(input, history) { list.scrollToItem(0) }
    val checked = rows.count { it.tip != null || it.cancelled }
    val progress = if (history) checked else rows.size
    BackHandler(enabled = scanning || history) {
        if (scanning) scanning = false else input.history = false
    }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    fun save(block: suspend () -> Unit) {
        if (saving) return
        saving = true
        scanning = false
        error = null
        scope.launch {
            try { block() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: DraftChanged) {
                android.widget.Toast.makeText(appContext, "Трасса изменилась. Проверь сохранённый список.", android.widget.Toast.LENGTH_LONG).show()
            }
            catch (e: Exception) { error = e.message ?: "Не удалось сохранить" }
            finally { saving = false }
        }
    }

    if (scanning) TripScanner(input, draft?.startedAt ?: 0L, earlier, onStop = {
        scanning = false
        error = null
        filter = 0
    })
    val showBoard = inList && !history && !scanning && rows.size == expected && expected > 0
    if (shift != null && draft == null && !showBoard && rows.isNotEmpty()) {
        cz.courierledger.addresses.PrepareRouteMap(listOf(Warehouses.addresses.getValue(input.warehouse)) + rows.map { it.address })
    }
    if (shift != null && showBoard) {
        val hints = rememberRouteHints(rows.map {it.address} + Warehouses.addresses.getValue(input.warehouse))
        val points = rows.mapNotNull { row ->
            hints[row.address]?.point?.let { row.address.trim() to it }
        }.toMap()
        val token = input.planToken
        LaunchedEffect(repo, shift.id, token, points) {
            if (points.isNotEmpty()) {
                kotlinx.coroutines.delay(240)
                try { repo.trips.rememberPoints(shift.id,token,points) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { error = "Не удалось сохранить точки карты на устройстве" }
            }
        }
        RouteBoard(input, draft != null, routeNo, error, saving, onFuel, onHome,
            onEdit = { editing = it },
            onPlan = { input.inList = false },
            onStart = { save { input.depart(repo.trips, shift.id) } },
            onDiscard = { confirmDiscard = true },
            hints = hints,
            scroll = routeScroll)
    } else Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(when {
                history -> "История заказов"
                draft != null -> "Трасса в пути"
                inList -> "Список клиентов"
                else -> "Новая трасса"
            }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        if (shift == null) {
            item {
                Text("Сначала встань в очередь. FuelFinder доступен и без смены.")
                Button(onClick = onHome, modifier = Modifier.fillMaxWidth()) { Text("К смене") }
            }
        } else {
            if (input.persistenceError) item {
                Text("Не удалось сохранить трассу на телефоне. Не закрывай приложение до подтверждения.", color = MaterialTheme.colorScheme.error)
            }
            if (!inList) {
                item {
                    Text("ПОСЛЕ ЗАГРУЗКИ    01 / 02", color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("До первой доставки покажи в одном кадре Zbýv. zakázek и оставшиеся километры в меню Rohlík.")
                }
            } else {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$progress / $expected", fontSize = 32.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        Text(if (history) "Чаевые  " + Money(rows.sumOf { it.tip ?: 0L }).czkText()
                             else "${input.type}  ·  ${bagTotal(rows)} пак.",
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LinearProgressIndicator(progress = { (progress.toFloat() / expected.coerceAtLeast(1)).coerceIn(0f,1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    input.remainingKm?.let { km ->
                        Text("План трассы  ·  ${formatRouteKm(km)} км", modifier = Modifier.padding(top = 6.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val missing = rows.indexOfFirst { !it.cancelled && it.bags < 0 }
                    if (missing >= 0 && !scanning) {
                        TextButton(onClick = { editing = missing }, enabled = !saving) {
                            Text("Уточнить пакеты · заказ №${missing + 1}", color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
            if (!inList) {
                item {
                    if (!scanning) Button(onClick = { scanning = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Считать заказы и километры")
                    }
                    OutlinedTextField(input.count, { input.count = it.filter(Char::isDigit).take(3) },
                        label = { Text("Заказов на трассе") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    if (!scanning) PlannedMileage(input)
                    Text("Тип трассы", modifier = Modifier.padding(top = 16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RouteType.entries.forEach { t ->
                            FilterChip(selected = input.type == t, onClick = { input.type = t },
                                label = { Text(when(t) { RouteType.OT -> "OT"; RouteType.REGION -> "Region ×2"; RouteType.EXPRESS -> "Express" }) })
                        }
                    }
                    Text("Склад")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Warehouse.entries.forEach { w ->
                            FilterChip(selected = input.warehouse == w, onClick = { input.warehouse = w },
                                label = { Text(when(w) { Warehouse.LIBOC -> "Liboc"; Warehouse.CHRASTANY -> "Chrášťany"; Warehouse.HORNI_POCERNICE -> "HP" }) })
                        }
                    }
                    if (expected < rows.size) Text("Сохранено заказов · ${rows.size}. Повторно считай счётчик или введи полное количество.", color = MaterialTheme.colorScheme.error)
                    Button(onClick = { input.inList = true; scanning = false }, enabled = expected > 0 && expected >= rows.size,
                        modifier = Modifier.fillMaxWidth().height(54.dp)) { Text("К списку клиентов") }
                }
            } else if (draft == null || history) {
                item {
                    if (!scanning) {
                        Button(onClick = { scanning = true; error = null }, enabled = !saving && progress < expected && (!history || historyReady),
                            modifier = Modifier.fillMaxWidth()) {
                            Text(if (history) "Сканировать историю" else "Сканировать список")
                        }
                        if (!history) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { editing = rows.size }, enabled = rows.size < expected) { Text("+ Вручную") }
                            TextButton(onClick = { input.inList = false }) { Text("Исправить план") }
                        }
                    }
                    if (history) {
                        if (checked < expected && !scanning) {
                            val pending = rows.indices.filter { rows[it].tip == null && !rows[it].cancelled }
                            Text("Осталось сверить  ·  " + pending.joinToString { "#${it+1}" },
                                color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
                        }
                        Text("Открой заказ, чтобы исправить адрес, сверить карго, ввести чаевые или отметить отмену.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (repeats.isNotEmpty()) Text("Совпадений адресов  ·  ${repeats.size}. Каждый заказ считается отдельно.",
                        color = Color(0xFF92C2FF))
                }
            }
            if (inList && !scanning && history && checked == expected && historyReady) {
                item {
                    val paid = RouteCheck.delivered(rows)
                    val bill = EarningsCalculator.route(RouteMoneyInput(LocalDate.parse(shift.date), input.type,
                        paid.size, paid.sumOf { it.tip ?: 0L }, rate?.mondayThursdayHellers ?: 5000L,
                        rate?.fridaySundayHellers ?: 8000L))
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("ИТОГ ТРАССЫ  ·  ${EarningsCalculator.rings(input.type)} К", fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            Text(bill.gross.czkText(), fontWeight = FontWeight.Black, fontSize = 30.sp)
                            Text("Заказы  ${paid.size} / $expected    ·    ${bill.base.czkText()}")
                            Text("Пакеты  ${bagTotal(paid)}")
                            input.remainingKm?.let { Text("Километраж трассы  ${formatRouteKm(it)} км") }
                            if (bill.regionBonus.hellers > 0) Text("Region    + ${bill.regionBonus.czkText()}")
                            Text("Чаевые    + ${bill.tips.czkText()}")
                            if (paid.size < expected) Text("Отменено    ${expected - paid.size}")
                            if (repeats.isNotEmpty()) Text("Совпавшие адреса учтены раздельно. Проверь спорные заказы по карго.",
                                color = Color(0xFF92C2FF))
                            Button(onClick = {
                                if (draft != null) save { repo.trips.finish(draft, rows); onHome() }
                            }, modifier = Modifier.fillMaxWidth().height(54.dp), enabled = !saving && draft != null && paid.isNotEmpty()) {
                                Text("Подтвердить и закрыть трассу")
                            }
                            if (paid.isEmpty()) Text("Все заказы отменены. Вернись к трассе и отмени черновик.")
                        }
                    }
                }
            }
            if (error != null) item { Text(error.orEmpty(), color = MaterialTheme.colorScheme.error) }
            if (inList) {
                if (!scanning && rows.isNotEmpty()) item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(filter == 0, { filter = 0 }, { Text("Все  ${rows.size}") })
                        if (repeats.isNotEmpty() || filter == 1) FilterChip(filter == 1,
                            { filter = 1 }, { Text("Один адрес") })
                        if (history && (checked < expected || filter == 2)) FilterChip(filter == 2,
                            { filter = 2 }, { Text("Проверить") })
                    }
                }
                val visible = rows.indices.filter { idx -> when {
                    scanning -> true
                    filter == 1 -> rows[idx].key in repeats
                    filter == 2 -> rows[idx].tip == null && !rows[idx].cancelled
                    else -> true
                } }
                itemsIndexed(visible, key = { _, idx -> idx }) { _, index ->
                    val stop = rows[index]
                    val active = draft != null && !history
                    val tint = if (active && index == input.selected) MaterialTheme.colorScheme.primaryContainer
                               else MaterialTheme.colorScheme.surface
                    Surface(Modifier.fillMaxWidth().clickable(enabled = !scanning && !saving) {
                        if (active) {
                            input.selected = index
                            scope.launch { list.scrollToItem(0) }
                        } else editing = index
                    }, color = tint, shape = MaterialTheme.shapes.large) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text((index + 1).toString().padStart(2, '0'), color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                OrderSummary(stop,reviewing=history,
                                    onAddName=if (scanning || saving) null else ({ editing=index }))
                                if (stop.key in repeats) Text("Один адрес", color = Color(0xFF92C2FF), fontSize = 12.sp)
                                if (history && stop.key in earlier) Text("Уже был сегодня · сверь карго", color = Color(0xFFFFB265),fontSize = 12.sp)
                                if (history && stop.cargo.isNotBlank()) Text("Карго " + stop.cargo, fontSize = 12.sp)
                            }
                            if (draft == null && !scanning && !saving && rows.size > 1 && filter == 0) {
                                OrderMoves(input, index)
                            }
                        }
                    }
                }
                if (!scanning && (history || draft == null)) item {
                    if (history && rows.any { it.cancelled }) Text("Исключено отменённых заказов  ·  ${rows.count { it.cancelled }}")
                    if (progress != expected) Text("Проверь список. Сейчас $progress из $expected.", color = MaterialTheme.colorScheme.tertiary)
                    if (draft == null) Button(onClick = {
                        save { input.depart(repo.trips, shift.id) }
                    }, enabled = !saving && progress == expected, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                        Text("Начать трассу")
                    }
                    if (history && checked < expected) OutlinedButton(onClick = {
                        filter = 2; scope.launch { list.scrollToItem(0) }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Показать пропуски") }
                    if (history) TextButton(onClick = { input.history = false }) { Text("Продолжить трассу") }
                }
                if (draft != null && !history) item {
                    TextButton(onClick = { confirmDiscard = true }) { Text("Отменить черновик") }
                }
            }
        }
    }
    }
    editing?.let { index ->
        val original = rows.getOrNull(index)
        val vault = remember(input, index) { AddressStore.get(appContext, currentUid()) }
        var editError by remember(input, index) { mutableStateOf<String?>(null) }
        EditStop(original ?: Stop("", bags = UNKNOWN_BAGS), history, original != null && !history && draft == null,
            saving = saving, error = editError, onDismiss = { editing = null }, onSave = { updated, moveMarks ->
                if (updated != null && updated.cargo.isNotBlank() && rows.indices.any { it != index &&
                    RouteCheck.cargoKey(rows[it].cargo) == RouteCheck.cargoKey(updated.cargo) }) {
                    editError = "Один карго введён дважды. Проверь номер у клиента №${index + 1}."
                    return@EditStop
                }
                if (original != null && updated != null && original.address != updated.address && shift != null) {
                    editError = null
                    save {
                        try {
                            input.correctAddress(repo.trips, shift.id, draft, rows, index, updated) {
                                if (original.key.isNotBlank() && (moveMarks || original.key == updated.key)) {
                                    try { vault.correctAddress(original.address, updated.address) }
                                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (e: Exception) { throw MarkTransferFailure(e) }
                                }
                            }
                            editing = null
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: MarkTransferFailure) { editError = "Не удалось перенести метки. Проверь подключение и повтори." }
                        catch (_: DraftChanged) { editError = "Трасса изменилась. Открой список заново." }
                        catch (_: Exception) { editError = "Не удалось сохранить адрес. Проверь данные и повтори." }
                    }
                    return@EditStop
                }
                input.rows = rows.toMutableList().apply {
                    if (updated == null) removeAt(index) else if (index == size) add(updated) else set(index, updated)
                }
                error = null
                editing = null
            })
    }
    if (confirmDiscard && draft != null) AlertDialog(
        onDismissRequest = { confirmDiscard = false }, title = { Text("Удалить незакрытую трассу?") },
        text = { Text("Её заказы не попадут в расчёт. Предыдущие трассы сохранятся.") },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; save { repo.trips.discard(draft); onHome() } }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Назад") } })
}

@Composable
internal fun MoveAddressMarks(oldAddress: String, address: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val old = remember(oldAddress) { AddressHints.canonical(oldAddress) }
    val target = remember(address) { AddressHints.canonical(address) }
    if (old.isBlank() || target.isBlank() || old == target) return
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text("Перенести мои метки, заметки и точки", style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold)
            Text(if (checked) "Если это другой дом, сними галочку. Общие метки останутся общими."
                else "Метки останутся у прежнего адреса.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun EditStop(row: Stop, history: Boolean, removable: Boolean, saving: Boolean, error: String?,
                     onDismiss: () -> Unit, onSave: (Stop?, Boolean) -> Unit) {
    var address by remember { mutableStateOf(row.address) }
    var moveMarks by remember { mutableStateOf(true) }
    val invalidAddress = remember(address) { AddressHints.canonical(address).isBlank() || address.trim().length > 200 }
    var first by remember { mutableStateOf(row.firstName) }
    var last by remember { mutableStateOf(row.lastName) }
    var floor by remember { mutableStateOf(row.floor) }
    var window by remember { mutableStateOf(row.window) }
    var bags by remember { mutableStateOf(bagInput(row.bags)) }
    val preview = !history && row.tip == null && !row.cancelled
    val initialTip = if (preview) row.suggestedTip else row.tip
    var tip by remember { mutableStateOf(initialTip?.let { BigDecimal.valueOf(it,2).toPlainString() }.orEmpty()) }
    var cargo by remember { mutableStateOf(row.cargo) }
    var cancelled by remember { mutableStateOf(row.cancelled) }
    var scanCargo by remember { mutableStateOf(false) }
    var previousCargo by remember(scanCargo) { mutableStateOf<String?>(null) }
    val amount = remember(tip) {
        tip.trim().replace(',','.').takeIf { it.matches(Regex("""\d{1,6}(?:[.]\d{0,2})?""")) }
            ?.let { BigDecimal(it).movePointRight(2).longValueExact() }
    }
    val invalidBags = !cancelled && bags.toIntOrNull() == 0 && row.bags != 0
    val pendingTip = row.tip == null && tip.isBlank()
    val invalidTip = !cancelled && !pendingTip && (amount == null || amount !in 0..99_999_999L)
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, title = {
        Column {
            Text(if (history) "Сверка доставки" else "Детали заказа")
            if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    },
        text = {
            if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(first, { first = it.take(80) }, label = { Text("Имя") }, singleLine = true)
                OutlinedTextField(last, { last = it.take(100) }, label = { Text("Фамилия") }, singleLine = true)
                OutlinedTextField(address, { address = it.replace('\n', ' ').replace('\r', ' ') },
                    label = { Text("Адрес") }, modifier = Modifier.fillMaxWidth(), maxLines = 4,
                    isError = invalidAddress && address.isNotEmpty())
                if (invalidAddress && address.isNotEmpty()) Text(
                    if (address.trim().length > 200) "Сократи адрес до 200 символов." else "Укажи адрес латиницей.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                MoveAddressMarks(row.address, address, moveMarks) { moveMarks = it }
                OutlinedTextField(bags, { bags = it.filter(Char::isDigit).take(3) }, singleLine = true,
                    label = { Text("Пакеты") }, placeholder = { Text("?") }, isError = invalidBags,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (invalidBags) Text("Введи количество от 1 или оставь поле пустым.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else if (bags.isBlank() && !cancelled) Text("Проверь итог в конце строки Tašky.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                OutlinedTextField(floor, { floor = it.take(100) }, label = { Text("Этаж или ориентир") }, singleLine = true)
                if (history) {
                    row.suggestedTip?.let { suggested ->
                        TextButton(onClick = { tip = BigDecimal.valueOf(suggested, 2).toPlainString(); cancelled = false }) {
                            Text("Взять из списка · " + Money(suggested).czkText())
                        }
                    }
                }
                if (history || preview) {
                    OutlinedTextField(tip, { tip = it },
                        label = { Text(if (preview) "Чаевые до сверки, Kč" else "Чаевые, Kč") },
                        isError = invalidTip, enabled = !cancelled,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    if (invalidTip) Text("Укажи сумму в кронах, например 20,50.",color=MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                    else if (preview) Text("В доход попадёт только сумма после сверки с историей.",
                        color=MaterialTheme.colorScheme.onSurfaceVariant, style=MaterialTheme.typography.bodySmall)
                } else row.tip?.let { Text("Чаевые ✓ ${Money(it).czkText()}",color=Color(0xFF62E7AF)) }
                if (history) {
                    TextButton(onClick = { tip = "0"; cancelled = false }) { Text("Без чаевых") }
                } else {
                    OutlinedTextField(window, { window = it.take(30) }, label = { Text("Окно доставки") }, singleLine = true)
                }
                if (history) {
                    OutlinedTextField(cargo, { cargo = it.take(36) }, label = { Text("Карго для сверки") }, singleLine = true)
                    if (scanCargo) LiveReader("Покажи поле Cargo в карточке клиента.", onFrame = { frame ->
                        val id = RouteCheck.readCargo(frame.text)
                        if (id != null && id == previousCargo) { cargo = id; scanCargo = false }
                        previousCargo = id
                    }, onStop = { scanCargo = false })
                    else TextButton(onClick = { scanCargo = true }) { Text("Считать карго камерой") }
                    Text("Открой карточку клиента в Historie zakázek. Карго сверяется с заказами за день.", fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(cancelled, {cancelled = it}); Text("Заказ отменён")
                    }
                }
                if (removable) TextButton(onClick = { onSave(null, false) }) { Text("Удалить строку") }
            }
        }, confirmButton = {
            // A bag correction may leave a pending tip unresolved. Closing still requires a checked amount.
            TextButton(enabled = !saving && !invalidAddress && !invalidBags && !invalidTip,
                onClick = { onSave(row.copy(address = address.trim(), addressEdited = row.addressEdited || row.address != address.trim(),
                    bags = bagsFromInput(bags),
                    suggestedTip = if (preview) amount else row.suggestedTip,
                    tip = if (!history) row.tip else if (cancelled) null else amount, cancelled = cancelled, cargo = cargo.trim(),
                    firstName = first.trim(), lastName = last.trim(), window = window.trim(), floor = floor.trim()), moveMarks) }) { Text("Сохранить") }
        }, dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Назад") } })
}
