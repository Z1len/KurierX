package cz.courierledger.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.android.gms.tasks.Tasks
import cz.courierledger.CourierLedgerApp
import cz.courierledger.addresses.*
import cz.courierledger.db.OrderEntity
import cz.courierledger.db.Warehouse
import cz.courierledger.domain.*
import cz.courierledger.fuel.Geo
import cz.courierledger.maps.MapDot
import cz.courierledger.maps.StreetMap
import cz.courierledger.settings.AppSettings
import cz.courierledger.trips.reportTiming
import cz.courierledger.trips.visitDurationMs
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.*

private data class District(
    val name: String, val center: Geo?, val count: Long, val average: Long, val tipped: Long,
    val marked: Long, val difficult: Long, val median: Long?, val hourly: Long?
) {
    fun metric(layer: Int): String = when (layer) {
        0 -> reportCash(average)
        1 -> if (marked > 0) "${100 * difficult / marked}%" else "—"
        2 -> median?.let { "$it мин" } ?: "—"
        else -> hourly?.let { reportCash(it) + "/ч" } ?: "—"
    }
}

private data class AreaCell(
    val name: String, var center: Geo? = null, var count: Long = 0, var tips: Long = 0,
    var tipped: Long = 0, var marked: Long = 0, var difficult: Long = 0,
    var millis: Long = 0, var earnings: Long = 0, val visits: MutableList<Long> = mutableListOf()
) {
    fun summary() = District(name, center, count, tips / count.coerceAtLeast(1L), tipped, marked, difficult,
        archiveMedian(visits)?.let { ((it + 30_000L)/60_000L).coerceAtLeast(1L) }, if (millis > 0) (earnings * 3_600_000.0 / millis).roundToLong() else null)
}

// Never pass an actual customer's coordinates or street label into the regional map.
private fun cell(order: OrderEntity): Geo? {
    val lat = order.latitude?.takeIf { it in 48.4..51.2 } ?: return null
    val lon = order.longitude?.takeIf { it in 12.0..18.9 } ?: return null
    return Geo((lat * 20).roundToInt() / 20.0, (lon * 12).roundToInt() / 12.0)
}

private suspend fun privateDistricts(
    context: Context, uid: String?, snapshot: ReportSnapshot, days: Int, today: LocalDate
): List<District> {
    val repo = (context.applicationContext as CourierLedgerApp).repository
    val first = today.minusDays(days - 1L).toString()
    val routes = confirmedForProfile(snapshot.history, uid, legacyOwner(context, uid))
        .filter { it.route.routeDate in first..today.toString() }.associateBy { it.route.id }
    if (routes.isEmpty()) return emptyList()
    val data = repo.dao.rewardOrders().filter { it.routeId in routes }.groupBy { it.routeId }
    val vault = AddressStore.get(context, uid)
    val map = linkedMapOf<String, AreaCell>()
    for ((id, orders) in data) {
        currentCoroutineContext().ensureActive()
        val row = routes.getValue(id)
        val route = row.route
        val zones = mutableSetOf<String?>()
        val visited = hashSetOf<String>()
        val groups = if (row.factualOrders == orders.size) orders.groupBy { it.id }
            else orders.groupBy { it.mergeGroupId?.let { group -> -group } ?: it.id }
        for (group in groups.values) {
            val order = group.first()
            val name = archiveQuarter(order.rawAddress)
            val point = cell(order)
            // Only town/district names and coarse grid centroids are retained.
            val location = name?.takeIf { !it.any { ch -> ch.isDigit() } ||
                Regex("""(?i)praha\s*\d{1,2}""").matches(it) }
                ?: point?.let { "Зона ${it.lat} · ${(it.lon * 100).roundToInt()/100.0}" }
            zones.add(location)
            if (location == null) continue
            val area = map.getOrPut(location) { AreaCell(location) }
            if (area.center == null) area.center = point
            area.count++
            if (visited.add(AddressHints.canonical(order.rawAddress))) {
                visitDurationMs(context, id, order.rawAddress)?.takeIf { it > 0L }?.let { area.visits.add(it) }
            }
            val tip = group.sumOf { it.tipHellers }
            area.tips += tip
            if (tip > 0L) area.tipped++
            val tags = vault.tagHistory(AddressHints.id(order.rawAddress), route.routeDate)
            if (tags.any { it == Flag.LIFT || it == Flag.NO_LIFT || it == Flag.PARKING }) {
                area.marked++
                if (Flag.NO_LIFT in tags || Flag.PARKING in tags) area.difficult++
            }
        }
        // Never split a route's pay among unrelated areas or count reconciliation time as driving.
        val area = zones.singleOrNull()?.let { map[it] } ?: continue
        val stamps = reportTiming(context, route.shiftId, id)
        val start = stamps.getOrNull(0) ?: continue
        val end = stamps.getOrNull(3) ?: continue
        if (end > start && stamps.filterNotNull().zipWithNext().all { (a,b) -> a <= b }) {
            area.earnings += row.grossHellers
            area.millis += end - start
        }
    }
    check(uid == currentUid())
    return map.values.filter { it.count > 0 }.map { it.summary() }.sortedByDescending { it.count }
}

// Read only pre-aggregated server records. The courier client never queries another user's
// operations or posts individual orders/coordinates to the statistics collection.
private fun sharedDistricts(days: Int, today: LocalDate): List<District> {
    val db = FirebaseFirestore.getInstance()
    val doc = db.collection("districtSummaries").document("${today}_$days")
    val rows = Tasks.await(doc.get(Source.SERVER), 8, TimeUnit.SECONDS).get("areas") as? List<*> ?: return emptyList()
    return rows.mapNotNull { item ->
        val entry = item as? Map<*, *> ?: return@mapNotNull null
        fun number(key: String) = (entry[key] as? Number)?.toLong()?.takeIf { it >= 0L }
        val count = number("orders") ?: return@mapNotNull null
        val drivers = number("couriers") ?: return@mapNotNull null
        if (!mayShowDistrict(count, drivers)) return@mapNotNull null
        val name = (entry["district"] as? String)?.takeIf { it.length in 2..54 && '/' !in it } ?: return@mapNotNull null
        val lat = (entry["lat"] as? Number)?.toDouble()?.takeIf { it in 48.4..51.2 } ?: return@mapNotNull null
        val lon = (entry["lon"] as? Number)?.toDouble()?.takeIf { it in 12.0..18.9 } ?: return@mapNotNull null
        val marked = number("marked")?.coerceAtMost(count) ?: 0L
        District(name, Geo((lat*20).roundToInt()/20.0,(lon*12).roundToInt()/12.0), count,
            number("tipHellers")?.div(count) ?: return@mapNotNull null,
            number("tipped")?.coerceAtMost(count) ?: 0L, marked,
            number("difficult")?.coerceAtMost(marked) ?: 0L, number("visitMedianMinutes"), number("hourlyHellers"))
    }
}

@Composable
internal fun DistrictScreen(snapshot: ReportSnapshot, today: LocalDate, onBack: () -> Unit) {
    val context = LocalContext.current
    val uid = currentUid()
    val vault = remember(uid) { AddressStore.get(context, uid) }
    val online by vault.mapsAllowed.collectAsState()
    val revision by vault.version.collectAsState()
    var layer by rememberSaveable { mutableIntStateOf(0) }
    var days by rememberSaveable { mutableIntStateOf(30) }
    var shared by rememberSaveable { mutableStateOf(false) }
    var country by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selected by remember(days, shared, country, uid) { mutableStateOf<String?>(null) }
    var error by remember(days, shared, uid, snapshot, revision) { mutableStateOf(false) }
    var series by remember(days, shared, uid, snapshot, revision) { mutableStateOf<List<District>?>(null) }
    LaunchedEffect(days, shared, uid, snapshot, revision) {
        try {
            series = withContext(Dispatchers.IO) {
                if (shared) sharedDistricts(days, today) else privateDistricts(context, uid, snapshot, days, today)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
    }
    val all = series.orEmpty()
    val anchor = when (AppSettings(context).defaultWarehouse) {
        Warehouse.LIBOC -> Geo(50.09,14.31)
        Warehouse.CHRASTANY -> Geo(50.05,14.24)
        Warehouse.HORNI_POCERNICE -> Geo(50.1,14.62)
    }
    val visible = all.filter { country || it.center == null || it.center.meters(anchor) < 40_000 }
    val focused = visible.firstOrNull { it.name == selected } ?: visible.firstOrNull()
    val located = visible.filter { it.center != null }
    val dots = located.map { MapDot(requireNotNull(it.center), it.metric(layer), active = it == focused) }
    val layers = listOf("Чаевые", "Сложность", "У дома", "Доход в час")
    BackHandler(onBack = onBack)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Text("Карта районов", style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!shared, onClick = { shared = false }, label = { Text("Мои доставки") })
                FilterChip(shared, onClick = { shared = true }, label = { Text("Все курьеры") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (n in listOf(7, 30)) FilterChip(days == n, onClick = { days = n }, label = { Text("$n дней") })
                FilterChip(country, onClick = { country = !country }, label = { Text("Вся Чехия") })
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(layers.size) { i -> FilterChip(layer == i, onClick = { layer = i }, label = { Text(layers[i]) }) }
            }
        }
        item {
            key(country, days, shared) {
                StreetMap(dots, emptyList(), Modifier.fillMaxWidth().height(238.dp), online, false,
                    caption = if (dots.isEmpty()) "Нет районов с координатами" else "",
                    expanded = expanded, onExpanded = { expanded = it },
                    onDot = { index -> selected = located.getOrNull(index)?.name })
            }
            Spacer(Modifier.height(8.dp))
            Text(if (shared) "Только сводки от 30 доставок и 5 курьеров." else "Личная сводка. На карте отмечены районы без точных адресов.", style = MaterialTheme.typography.bodySmall)
            if (error) Text(if (shared) "Общая сводка пока недоступна. Покажи свои доставки." else "Не удалось открыть статистику.")
            else if (series == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (visible.isEmpty()) Text("Мало данных за этот период.")
        }
        if (focused != null) item {
            ArchiveCard(focused.name) {
                ArchiveLine(layers[layer], focused.metric(layer), ReportPositive)
                ArchiveLine("Заказы", focused.count.toString())
                when (layer) {
                    0 -> ArchiveLine("С чаевыми", "${focused.tipped*100/focused.count}%")
                    1 -> ArchiveLine("С метками", "${focused.marked*100/focused.count}%")
                    2 -> Text(if (focused.median == null) "Нет надёжных отметок прибытия и отъезда." else "Медиана времени у дома. Несколько заказов за визит считаются один раз.")
                    3 -> Text("Только трассы в одном районе с полным временем от очереди до возврата.")
                }
            }
        }
        items(visible) { area ->
            TextButton(onClick = { selected = area.name }, modifier = Modifier.fillMaxWidth()) {
                ArchiveLine(area.name, area.metric(layer), if (area == focused) ReportPositive else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
