package cz.courierledger.ui

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.courierledger.addresses.*
import cz.courierledger.db.CustomerOrderRow
import cz.courierledger.domain.*
import cz.courierledger.maps.MapLauncher
import cz.courierledger.settings.AppSettings
import cz.courierledger.trips.reportTiming
import cz.courierledger.trips.timingRevision
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

private val ruDate = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ru"))
private val ruMonth = DateTimeFormatter.ofPattern("LLLL yyyy", Locale("ru"))
private val markedTime = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
private val phases = listOf("Ожидание", "Погрузка", "Вне склада", "Мимо фронты")
private val phaseColors = listOf(Color(0xffe6ba58), Color(0xff699aff), Color(0xff73dab3), Color(0xffbf89ee))

private fun String.monthTitle() = YearMonth.parse(this).format(ruMonth).replaceFirstChar { it.titlecase() }

@Composable
internal fun ArchiveLine(label: String, result: String, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(result, Modifier.widthIn(max = 185.dp), color = tint, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun ArchiveCard(title: String, block: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            block()
        }
    }
}

private data class MonthDetails(
    val best: List<CustomerOrderRow>, val bags: Int, val unknownBags: Int, val stairs: Int,
    val unknownLift: Int, val km: Double, val distances: Int, val area: String?, val awards: List<String>
)

private suspend fun monthData(
    context: Context, repo: CourierRepository, uid: String?, month: String, routes: List<RouteHistorySummary>
): MonthDetails {
    val ids = routes.mapTo(hashSetOf()) { it.route.id }
    val orders = repo.dao.observeCustomerOrders().first().filter { it.routeId in ids }.distinctBy { it.orderId }
    val vault = AddressStore.get(context, uid)
    val hashes = hashMapOf<String, String>()
    var stairs = 0
    var unknown = 0
    for (row in orders) {
        currentCoroutineContext().ensureActive()
        val key = hashes.getOrPut(row.displayAddress) { AddressHints.id(row.displayAddress) }
        val tags = vault.tagHistory(key, row.routeDate)
        if (Flag.NO_LIFT in tags) stairs++ else if (Flag.LIFT !in tags) unknown++
    }
    val closed = routes.filter { it.route.finishedAt != null }.mapTo(hashSetOf()) { it.route.id }
    val distance = KurierXFeatureStore(context).routeMileageSnapshot().filterKeys { it in closed }
    val quarter = orders.mapNotNull { archiveQuarter(it.displayAddress) }.groupingBy { it }
        .eachCount().maxByOrNull { it.value }?.key
    val earned = profileUnlocked(context, uid).filterValues { it.startsWith("$month-") }.keys
    val awards = profileAwards.filter { it.id in earned }.map { it.title }
    check(uid == currentUid())
    return MonthDetails(highestTips(orders), orders.sumOf { it.packages.coerceAtLeast(0) },
        orders.count { it.packages < 0 }, stairs, unknown, distance.values.sum(), distance.size, quarter, awards)
}

@Composable
internal fun MyMonthsScreen(repo: CourierRepository, onBack: () -> Unit) = MonthsPanel(repo, null, onBack)

@Composable
private fun MonthsPanel(repo: CourierRepository, initialMonth: String?, onBack: () -> Unit) {
    val uid = currentUid()
    var snapshot by remember(repo, uid) { mutableStateOf<ReportSnapshot?>(null) }
    var failed by remember(repo, uid) { mutableStateOf(false) }
    LaunchedEffect(repo, uid) {
        try {
            withContext(Dispatchers.IO) { repo.reports().collectLatest { snapshot = it } }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    BackHandler(onBack = onBack)
    val latest = snapshot
    when {
        failed -> TextButton(onClick = onBack) { Text("Не удалось открыть архив · Назад") }
        latest != null -> MonthList(repo, uid, latest, initialMonth, onBack)
        else -> LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun MonthList(repo: CourierRepository, uid: String?, snapshot: ReportSnapshot, initialMonth: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val months = remember(snapshot, uid) {
        confirmedForProfile(snapshot.history, uid, legacyOwner(context, uid)).groupBy { it.route.routeDate.take(7) }
    }
    val available = remember(months) { months.keys.sortedDescending() }
    var choice by rememberSaveable(uid, initialMonth) { mutableStateOf<String?>(initialMonth) }
    val month = choice?.takeIf { it in months } ?: available.firstOrNull()
    val routes = month?.let { months[it] }.orEmpty()
    val revision by remember(uid) { AddressStore.get(context, uid).version }.collectAsState()
    var data by remember(month, snapshot, uid, revision) { mutableStateOf<MonthDetails?>(null) }
    var failed by remember(month, snapshot, uid, revision) { mutableStateOf(false) }
    var focusDay by rememberSaveable(uid) { mutableStateOf<String?>(null) }
    if (focusDay != null) {
        ArchiveDayScreen(snapshot, requireNotNull(focusDay)) { focusDay = null }
        return
    }
    LaunchedEffect(month, snapshot, uid, revision) {
        if (month == null) return@LaunchedEffect
        try { data = withContext(Dispatchers.IO) { monthData(context, repo, uid, month, routes) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val days = remember(routes) { routes.groupBy { it.route.routeDate }.toSortedMap(reverseOrder()) }
    val count = routes.sumOf { it.factualOrders }
    val detail = data
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Text("Мои месяцы", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Личный архив · подтверждённые доставки", style = MaterialTheme.typography.bodySmall)
        }
        if (month == null) {
            item { Text("После первой подтверждённой трассы здесь появятся итоги месяца.") }
        } else {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(available) { m ->
                        FilterChip(selected = m == month, onClick = { choice = m }, label = { Text(m.monthTitle()) })
                    }
                }
            }
            item {
                ArchiveCard(month.monthTitle()) {
                    Text(reportCash(routes.sumOf { it.grossHellers - it.tipsHellers }),
                        color = ReportPositive, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    Text("По трассам без чаевых", style = MaterialTheme.typography.bodySmall)
                    ArchiveLine("Чаевые", reportCash(routes.sumOf { it.tipsHellers }))
                    ArchiveLine("Итого", reportCash(routes.sumOf { it.grossHellers }))
                    HorizontalDivider()
                    ArchiveLine("Заказы", "$count")
                    ArchiveLine("Смены", routes.distinctBy { it.route.shiftId }.size.toString())
                    ArchiveLine("Трассы", routes.size.toString())
                    ArchiveLine("Кольца", routes.sumOf { EarningsCalculator.rings(it.route.routeType) }.toString())
                    ArchiveLine("Рекорд за день", (days.values.maxOfOrNull { day -> day.sumOf { it.factualOrders } } ?: 0).toString())
                    if (detail != null) {
                        val missing = routes.size - detail.distances
                        ArchiveLine("Километры", if (detail.distances == 0) "—" else
                            String.format(Locale("ru"), "%.1f км", detail.km))
                        if (missing > 0) Text("Без пробега · $missing из ${routes.size} трасс", style = MaterialTheme.typography.bodySmall)
                        ArchiveLine("Пакеты", detail.bags.toString())
                        if (detail.unknownBags > 0) ArchiveLine("Без числа пакетов", detail.unknownBags.toString())
                        ArchiveLine("Без лифта", detail.stairs.toString())
                        ArchiveLine("Лифт неизвестен", detail.unknownLift.toString())
                        ArchiveLine("Частый район", detail.area ?: "—")
                    } else if (failed) Text("Не удалось прочитать детали месяца.") else LinearProgressIndicator()
                }
            }
            if (detail != null) {
                item {
                    ArchiveCard("Рекорд чаевых за заказ") {
                        val best = detail.best.firstOrNull()
                        if (best == null) Text("В этом месяце без чаевых")
                        else {
                            Text(reportCash(best.tipHellers), style = MaterialTheme.typography.headlineSmall, color = ReportPositive)
                            Text("Все заказы с этой суммой · ${detail.best.size}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(detail.best, key = { "tip-${it.orderId}" }) { row ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = row.displayAddress.isNotBlank()) {
                            MapLauncher.openAddress(context, row.displayAddress, AppSettings(context).mapProvider)
                                .onFailure { Toast.makeText(context, "Не удалось открыть карту", Toast.LENGTH_SHORT).show() }
                        }.padding(14.dp)) {
                        Text("${row.firstName} ${row.lastName}".trim().ifBlank { "Имя не указано" }, fontWeight = FontWeight.Bold)
                        Text(LocalDate.parse(row.routeDate).format(ruDate), style = MaterialTheme.typography.bodySmall)
                        Text(row.displayAddress.ifBlank { "Адрес не указан" }, color = MaterialTheme.colorScheme.primary)
                    }
                }
                item {
                    val level = (count / 50).coerceIn(1,22)
                    ArchiveCard("Горилла месяца · $level / 22") {
                        Text(profileForms[level-1].first)
                        if (detail.awards.isNotEmpty()) Text(detail.awards.joinToString(" · "), color = ReportPositive)
                        else Text("Новых наград нет", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { Text("Дни месяца", style = MaterialTheme.typography.titleMedium) }
            items(days.keys.toList()) { day ->
                val rows = days.getValue(day)
                TextButton(onClick = { focusDay = day }, modifier = Modifier.fillMaxWidth()) {
                    ArchiveLine(LocalDate.parse(day).format(ruDate), reportCash(rows.sumOf { it.grossHellers }) + "  ›")
                }
            }
        }
    }
}

private fun readTimes(context: Context, snapshot: ReportSnapshot, uid: String?, day: String): Pair<List<ArchiveTiming>, List<ArchiveTiming>> {
    val eligible = confirmedForProfile(snapshot.history, uid, legacyOwner(context, uid))
        .groupBy { it.route.shiftId }
    val first = LocalDate.parse(day).minusDays(90).toString()
    val history = snapshot.history.sortedBy { it.shift.startedAt }.flatMap { shift ->
        val rows = eligible[shift.shift.id].orEmpty()
        if (rows.none { it.route.routeDate in first..day }) return@flatMap emptyList()
        timeline(rows, shift.shift.endedAt) { reportTiming(context, shift.shift.id, it) }
    }
    return history.filter { it.route.route.routeDate == day } to history.filter { it.route.route.routeDate < day }
}

@Composable
private fun ArchiveDuration(parts: List<Long?>) {
    val total = parts.sumOf { it ?: 0L }
    if (total > 0L) {
        Row(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(13.dp).clip(RoundedCornerShape(8.dp))) {
            parts.forEachIndexed { index, part ->
                if (part != null && part > 0) Box(Modifier.fillMaxHeight().weight(part.toFloat()/total.toFloat()).background(phaseColors[index]))
            }
        }
    }
    phases.forEachIndexed { index, name ->
        ArchiveLine(name, parts[index]?.let { reportTime(it / 60_000) } ?: "—", phaseColors[index])
    }
}

@Composable
internal fun ArchiveDayScreen(snapshot: ReportSnapshot, day: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val uid = currentUid()
    val revision by remember(context) { timingRevision(context) }.collectAsState()
    val timings by produceState<Pair<List<ArchiveTiming>, List<ArchiveTiming>>?>(null, snapshot, day, uid, revision) {
        value = withContext(Dispatchers.IO) { readTimes(context, snapshot, uid, day) }
    }
    BackHandler(onBack = onBack)
    val data = timings
    val rows = data?.first.orEmpty()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Text("Куда ушло время", style = MaterialTheme.typography.headlineSmall)
            Text(LocalDate.parse(day).format(ruDate))
        }
        if (data == null) item { LinearProgressIndicator() }
        else if (rows.isEmpty()) item { Text("За этот день подтверждённых трасс нет.") }
        else {
            val sums = phases.indices.map { index ->
                rows.mapNotNull { it.parts[index] }.takeIf { it.size == rows.size }?.sum()
            }
            item {
                ArchiveCard("Весь день · ${rows.sumOf { it.route.factualOrders }} заказов") {
                    ArchiveDuration(sums)
                    Text(archiveInsight(rows, data.second), color = ReportPositive)
                    if (sums.any { it == null }) Text("Прочерк означает, что есть пропущенные отметки.", style = MaterialTheme.typography.bodySmall)
                }
            }
            items(rows.size) { i ->
                val row = rows[i]
                var expanded by rememberSaveable(row.route.route.id) { mutableStateOf(false) }
                ArchiveCard("Трасса ${i+1} · ${row.route.route.routeType}") {
                    ArchiveLine("Заказы", row.route.factualOrders.toString())
                    ArchiveLine("Чаевые", reportCash(row.route.tipsHellers))
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Свернуть" else "Показать отметки") }
                    if (expanded) {
                        ArchiveDuration(row.parts)
                        HorizontalDivider()
                        val labels = listOf("В очереди", "Рампа", "Выезд", "Возврат",
                            if (rows.getOrNull(i+1)?.route?.route?.shiftId == row.route.route.shiftId) "Новая очередь" else "Закрытие смены")
                        row.stamps.forEachIndexed { index, at ->
                            ArchiveLine(labels[index], at?.let { markedTime.format(Instant.ofEpochMilli(it)) } ?: "—")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReportRecap(repo: CourierRepository) {
    val context = LocalContext.current
    val uid = currentUid()
    val prefs = remember(uid) { context.getSharedPreferences("kx_recap_"+AddressHints.account(uid), Context.MODE_PRIVATE) }
    val latest by produceState<ReportSnapshot?>(null, repo, uid) {
        try { withContext(Dispatchers.IO) { repo.reports().collectLatest { value = it } } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = null }
    }
    val snapshot = latest ?: return
    val today = LocalDate.now()
    val yesterdayMonth = YearMonth.from(today).minusMonths(1).toString()
    val eligible = remember(uid, snapshot) { confirmedForProfile(snapshot.history, uid, legacyOwner(context, uid)) }
    val completed = snapshot.history.filter { it.shift.endedAt != null }.mapTo(hashSetOf()) { it.shift.id }
    val daily = eligible.filter { it.route.routeDate == today.toString() && it.route.shiftId in completed }
    val previous = eligible.filter { it.route.routeDate.startsWith("$yesterdayMonth-") }
    val key = if (daily.isNotEmpty() && !prefs.contains("day.$today")) "day.$today"
        else if (previous.isNotEmpty() && !prefs.contains("month.$yesterdayMonth")) "month.$yesterdayMonth" else return
    var closed by remember(key, uid) { mutableStateOf(false) }
    if (closed) return
    val isDay = key.startsWith("day.")
    val chosen = if (isDay) daily else previous
    val note by produceState("", key, snapshot) {
        if (isDay) value = withContext(Dispatchers.IO) { val (now, before) = readTimes(context, snapshot, uid, today.toString()); archiveInsight(now, before) }
    }
    var show by remember(key) { mutableStateOf(false) }
    ArchiveCard(if (isDay) "Итоги дня" else "Готов отчёт за ${yesterdayMonth.monthTitle().lowercase()}") {
        ArchiveLine("Заказы · ${chosen.sumOf { it.factualOrders }}", reportCash(chosen.sumOf { it.grossHellers }), ReportPositive)
        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { show = true }) { Text(if (isDay) "Куда ушло время" else "Мои месяцы") }
            TextButton(onClick = { prefs.edit().putBoolean(key, true).apply(); closed = true }) { Text("Скрыть") }
        }
    }
    if (show) Dialog(onDismissRequest = { show = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().systemBarsPadding(), color = MaterialTheme.colorScheme.background) {
            if (isDay) ArchiveDayScreen(snapshot, today.toString()) { show = false }
            else MonthsPanel(repo, yesterdayMonth) { show = false }
        }
    }
}
