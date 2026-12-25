package cz.courierledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.RouteMoneyInput
import cz.courierledger.fuel.Warehouses
import cz.courierledger.addresses.AddressFlags
import cz.courierledger.addresses.AddressHints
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.Money
import cz.courierledger.maps.MapLauncher
import cz.courierledger.settings.AppSettings
import cz.courierledger.trips.*
import kotlinx.coroutines.launch
import java.math.BigDecimal

internal class TripInput(defaultWarehouse: Warehouse, draft: TripDraft?) {
    var count by mutableStateOf(draft?.expected?.toString().orEmpty())
    var type by mutableStateOf(draft?.routeType ?: RouteType.OT)
    var warehouse by mutableStateOf(draft?.warehouse ?: defaultWarehouse)
    var rows by mutableStateOf(draft?.let(TripStore::decode).orEmpty())
    var history by mutableStateOf(draft?.let(TripStore::reviewing) ?: false)
    var persistenceError by mutableStateOf(false)
    var inList by mutableStateOf(draft != null)
    var selected by mutableIntStateOf(draft?.let(TripStore::selected) ?: 0)
}

@Composable
internal fun TripScreen(repo: CourierRepository, shift: ShiftEntity?, draft: TripDraft?, input: TripInput,
                       onFuel: (String) -> Unit, onHome: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { AppSettings(context) }
    var scanning by remember(draft?.token) { mutableStateOf(false) }
    var error by remember(draft?.token) { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var editing by remember(draft?.token) { mutableStateOf<Int?>(null) }
    val haptic = LocalHapticFeedback.current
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
    var warnings by remember(input) { mutableStateOf(emptySet<String>()) }
    val checked = rows.count { it.tip != null || it.cancelled }
    val progress = if (history) checked else rows.size
    var prevCounter by remember(scanning) { mutableStateOf<Int?>(null) }
    var previousFrame by remember(scanning) { mutableStateOf(emptyList<cz.courierledger.trips.Card>()) }
    BackHandler(enabled = scanning || history) {
        if (scanning) scanning = false else input.history = false
    }
    fun save(block: suspend () -> Unit) {
        if (saving) return
        saving = true
        scanning = false
        error = null
        scope.launch {
            try { block() } catch (e: Exception) { error = e.message ?: "Не удалось сохранить" }
            finally { saving = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (shift != null && inList && !scanning && !history && rows.size == expected && rows.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                cz.courierledger.addresses.RouteWarnings(rows.map { it.address }) { warnings = it }
            }
        }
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
                Text("Не удалось сохранить сверку на телефоне. Не закрывай приложение до подтверждения.", color = MaterialTheme.colorScheme.error)
            }
            if (!inList) {
                item {
                    Text("ПОСЛЕ ЗАГРУЗКИ    01 / 02", color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("До первой доставки считай Zbýv. zakázek в главном меню рабочего телефона.")
                }
            } else {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$progress / $expected", fontSize = 32.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        Text(if (history) "Чаевые  " + Money(rows.sumOf { it.tip ?: 0L }).czkText()
                             else "${input.type}  ·  ${rows.sumOf { it.bags }} пак.",
                             color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LinearProgressIndicator(progress = { (progress.toFloat() / expected.coerceAtLeast(1)).coerceIn(0f,1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
            if (scanning) {
                item {
                    LiveReader(when {
                        history -> "Листай Historie zakázek от новых к старым. Проверяй время и суммы."
                        inList -> "Листай плавно. Оставляй одну карточку с прошлого кадра."
                        else -> "Удерживай счётчик в кадре до подтверждения."
                    }, onFrame = { frame ->
                        if (!inList) {
                            val v = RouteCheck.expected(frame.text)
                            if (v != null && v == prevCounter) { input.count = v.toString(); scanning = false; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                            prevCounter = v
                        } else {
                            val cards = FrameReader.cards(frame, history, draft?.startedAt ?: 0L)
                            if (cards.isNotEmpty() && cards == previousFrame) {
                                val old = input.rows
                                input.rows = if (history) RouteCheck.reconcile(old, cards, earlier)
                                    else RouteCheck.extend(old, cards, expected)
                                if (input.rows != old) {
                                    error = null
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                if (if (history) input.rows.all { it.tip != null || it.cancelled } else input.rows.size == expected) {
                                    scanning = false
                                    filter = 0
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                            previousFrame = cards
                        }
                    }, onStop = { scanning = false })
                }
            }
            if (!inList) {
                item {
                    if (!scanning) Button(onClick = { scanning = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Считать счётчик")
                    }
                    OutlinedTextField(input.count, { input.count = it.filter(Char::isDigit).take(3) },
                        label = { Text("Заказов на трассе") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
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
                    Button(onClick = { input.inList = true; scanning = false }, enabled = expected > 0,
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
                        Text("Открой строку, чтобы сверить карго, ввести чаевые или отметить отмену.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (repeats.isNotEmpty()) Text("Совпадений адресов  ·  ${repeats.size}. Каждый заказ считается отдельно.",
                        color = Color(0xFF92C2FF))
                }
            } else {
                item {
                    Text("ТОЧКА  ${input.selected + 1}  /  $expected", color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    val selected = rows.getOrNull(input.selected)
                    if (selected != null) {
                        Text(selected.address, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
                        AddressFlags(selected.address)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                MapLauncher.openAddress(context, selected.address, settings.mapProvider)
                                    .onFailure { error = "Не удалось открыть навигатор" }
                            }, modifier = Modifier.weight(1f)) { Text("Навигатор") }
                            Button(onClick = { onFuel(selected.address) }, modifier = Modifier.weight(1f)) { Text("АЗС по пути") }
                        }
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { input.selected-- }, enabled = input.selected > 0) { Text("‹ Назад") }
                        TextButton(onClick = {
                            MapLauncher.openAddress(context, Warehouses.addresses.getValue(draft.warehouse), settings.mapProvider)
                                .onFailure { error = "Не удалось открыть навигатор" }
                        }) { Text("К складу") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { input.selected++ }, enabled = input.selected < rows.lastIndex) { Text("Далее ›") }
                    }
                    OutlinedButton(onClick = { input.history = true; error = null },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("На складе  ·  Сверить историю") }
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
                        if (!history && (warnings.isNotEmpty() || filter == 3)) FilterChip(filter == 3,
                            { filter = 3 }, { Text("Сложные") })
                        if (history && (checked < expected || filter == 2)) FilterChip(filter == 2,
                            { filter = 2 }, { Text("Проверить") })
                    }
                }
                val visible = rows.indices.filter { idx -> when {
                    scanning -> true
                    filter == 1 -> rows[idx].key in repeats
                    filter == 2 -> rows[idx].tip == null && !rows[idx].cancelled
                    filter == 3 -> rows[idx].address in warnings
                    else -> true
                } }
                itemsIndexed(visible, key = { _, idx -> idx }) { _, index ->
                    val stop = rows[index]
                    val active = draft != null && !history
                    val tint = if (stop.address in warnings) Color(0xFF3C1E21)
                               else if (active && index == input.selected) MaterialTheme.colorScheme.primaryContainer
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
                                Text(stop.address, fontWeight = FontWeight.SemiBold)
                                Text("${stop.bags} пак.", style = MaterialTheme.typography.bodySmall)
                                if (stop.key in repeats) Text("Один адрес", color = Color(0xFF92C2FF), fontSize = 12.sp)
                                if (history && stop.key in earlier) Text("Уже был сегодня · сверь карго", color = Color(0xFFFFB265),fontSize = 12.sp)
                                if (history && stop.cargo.isNotBlank()) Text("Карго " + stop.cargo, fontSize = 12.sp)
                                if (!scanning && !history && (!active || input.selected != index)) AddressFlags(stop.address)
                            }
                            if (history) Text(when {
                                stop.cancelled -> "Отмена"
                                stop.tip == null -> "Проверить"
                                else -> Money(stop.tip).czkText()
                            }, color = if (stop.tip == null) Color(0xFFFFBE68) else Color(0xFF62E7AF), fontSize = 13.sp)
                        }
                    }
                }
                if (!scanning && (history || draft == null)) item {
                    if (history && rows.any { it.cancelled }) Text("Исключено отменённых заказов  ·  ${rows.count { it.cancelled }}")
                    if (progress != expected) Text("Проверь список. Сейчас $progress из $expected.", color = MaterialTheme.colorScheme.tertiary)
                    if (draft == null) Button(onClick = {
                        save { repo.trips.start(shift.id,input.type,input.warehouse,expected,rows) }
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
        EditStop(original ?: Stop(""), history, original != null && !history,
            onDismiss = { editing = null }, onSave = { updated ->
                if (updated != null && updated.cargo.isNotBlank() && rows.indices.any { it != index &&
                    RouteCheck.cargoKey(rows[it].cargo) == RouteCheck.cargoKey(updated.cargo) }) {
                    error = "Один карго введён дважды. Проверь номер у клиента №${index + 1}."
                    editing = null
                    scope.launch { list.scrollToItem(0) }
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
private fun EditStop(row: Stop, history: Boolean, removable: Boolean, onDismiss: () -> Unit, onSave: (Stop?) -> Unit) {
    var address by remember { mutableStateOf(row.address) }
    var bags by remember { mutableStateOf(row.bags.takeIf { it > 0 }?.toString().orEmpty()) }
    var tip by remember { mutableStateOf(row.tip?.let { BigDecimal.valueOf(it,2).toPlainString() }.orEmpty()) }
    var cargo by remember { mutableStateOf(row.cargo) }
    var cancelled by remember { mutableStateOf(row.cancelled) }
    var scanCargo by remember { mutableStateOf(false) }
    var previousCargo by remember(scanCargo) { mutableStateOf<String?>(null) }
    val amount = runCatching { BigDecimal(tip.replace(',','.')).movePointRight(2).longValueExact() }.getOrNull()
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (history) "Детали доставки" else "Адрес доставки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (history) Text(address, fontWeight = FontWeight.Bold)
                else OutlinedTextField(address, { address = it.take(200) }, label = { Text("Адрес") })
                OutlinedTextField(bags, { bags = it.filter(Char::isDigit).take(3) }, singleLine = true,
                    label = { Text("Пакеты") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (history) {
                    OutlinedTextField(tip, { tip = it.take(9) }, label = { Text("Чаевые, Kč") }, enabled = !cancelled,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    TextButton(onClick = { tip = "0"; cancelled = false }) { Text("Без чаевых") }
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
                if (removable) TextButton(onClick = { onSave(null) }) { Text("Удалить строку") }
            }
        }, confirmButton = {
            TextButton(enabled = address.isNotBlank() && (!history || cancelled || amount != null && amount in 0..99_999_999L),
                onClick = { onSave(Stop(address.trim(), bags.toIntOrNull() ?: 0, if (cancelled) null else amount, cancelled, cargo.trim())) }) { Text("Сохранить") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Назад") } })
}
