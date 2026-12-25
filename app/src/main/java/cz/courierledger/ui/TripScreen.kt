package cz.courierledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
    var history by mutableStateOf(false)
    var inList by mutableStateOf(draft != null)
    var selected by mutableIntStateOf(0)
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
    val expected = input.count.toIntOrNull() ?: 0
    val rows = input.rows
    val history = input.history
    val inList = input.inList
    val repeats = remember(rows) { RouteCheck.repeats(rows) }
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

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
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
                            if (v != null && v == prevCounter) { input.count = v.toString(); scanning = false }
                            prevCounter = v
                        } else {
                            val cards = FrameReader.cards(frame, history, draft?.startedAt ?: 0L)
                            if (cards.isNotEmpty() && cards == previousFrame) {
                                input.rows = if (history) RouteCheck.reconcile(input.rows, cards)
                                    else RouteCheck.extend(input.rows, cards, expected)
                                if (if (history) input.rows.all { it.tip != null || it.cancelled } else input.rows.size == expected)
                                    scanning = false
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
                        Button(onClick = { scanning = true; error = null }, enabled = !saving && progress < expected,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(if (history) "Сканировать историю" else "Сканировать список")
                        }
                        if (!history) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { editing = rows.size }, enabled = rows.size < expected) { Text("+ Вручную") }
                            TextButton(onClick = { input.inList = false }) { Text("Исправить план") }
                        }
                    }
                    if (history) {
                        Text("Проверь суммы. Открой строку, чтобы сверить карго, ввести чаевые или отметить отмену.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (repeats.isNotEmpty()) Text("Совпадений адресов  ·  ${repeats.size}. Каждый заказ считается отдельно.",
                        color = Color(0xFF92C2FF))
                }
            } else {
                item {
                    Text("Выбери ближайшую доставку в списке ниже.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val selected = rows.getOrNull(input.selected)
                    if (selected != null) {
                        Text(selected.address, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                MapLauncher.openAddress(context, selected.address, settings.mapProvider)
                                    .onFailure { error = "Не удалось открыть навигатор" }
                            }, modifier = Modifier.weight(1f)) { Text("Навигатор") }
                            Button(onClick = { onFuel(selected.address) }, modifier = Modifier.weight(1f)) { Text("АЗС по пути") }
                        }
                    }
                    OutlinedButton(onClick = { input.history = true; error = null },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("На складе  ·  Сверить историю") }
                }
            }
            if (error != null) item { Text(error.orEmpty(), color = MaterialTheme.colorScheme.error) }
            if (inList) {
                itemsIndexed(rows) { index, stop ->
                    val active = draft != null && !history
                    val tint = if (active && index == input.selected) MaterialTheme.colorScheme.primaryContainer
                               else MaterialTheme.colorScheme.surface
                    Surface(Modifier.fillMaxWidth().clickable(enabled = !scanning && !saving) {
                        if (active) input.selected = index else editing = index
                    }, color = tint, shape = MaterialTheme.shapes.large) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text((index + 1).toString().padStart(2, '0'), color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(stop.address, fontWeight = FontWeight.SemiBold)
                                Text("${stop.bags} пак.", style = MaterialTheme.typography.bodySmall)
                                if (stop.key in repeats) Text("Один адрес", color = Color(0xFF92C2FF), fontSize = 12.sp)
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
                    Button(onClick = {
                        save {
                            if (draft == null) repo.trips.start(shift.id,input.type,input.warehouse,expected,rows)
                            else { repo.trips.finish(draft,rows); onHome() }
                        }
                    }, enabled = !saving && progress == expected, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                        Text(if (draft == null) "Начать трассу" else "Подтвердить и закрыть трассу")
                    }
                    if (history) TextButton(onClick = { input.history = false }) { Text("Продолжить трассу") }
                }
                if (draft != null && !history) item {
                    TextButton(onClick = { confirmDiscard = true }) { Text("Отменить черновик") }
                }
            }
        }
    }
    editing?.let { index ->
        val original = rows.getOrNull(index)
        EditStop(original ?: Stop(""), history, original != null && !history,
            onDismiss = { editing = null }, onSave = { updated ->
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
                    Text("Видно в карточке клиента в Historie zakázek. Номер проверяется только на этой трассе.", fontSize = 12.sp)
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
