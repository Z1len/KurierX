package cz.courierledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.KurierXFeatureStore
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// During a shift change Room can emit the new shift and the old summaries separately.
internal fun closedInShift(id: Long?, rows: List<RouteUiSummary>) = rows.filter {
    val r = it.route
    r.shiftId == id && r.confirmed && r.finishedAt != null && r.deletedAt == null
}.sortedWith(compareBy({ it.route.finishedAt }, { it.route.id }))

internal data class ShiftDistance(val km: Double?, val known: Int, val count: Int)

internal fun shiftDistance(rows: List<RouteUiSummary>, distances: Map<Long, Double>): ShiftDistance {
    val known = rows.mapNotNull { distances[it.route.id] }
    return ShiftDistance(known.takeIf { it.isNotEmpty() }?.sumOf { java.math.BigDecimal.valueOf(it) }?.toDouble(), known.size, rows.size)
}

@Composable
private fun mileage(): Map<Long, Double> {
    val context = LocalContext.current
    val revision by KurierXFeatureStore.mileageRevision.collectAsState()
    return remember(context, revision) { KurierXFeatureStore(context).routeMileageSnapshot() }
}

@Composable
internal fun ShiftRingsCard(rows: List<RouteUiSummary>, planned: Int, onOpen: () -> Unit) {
    val rings = rows.sumOf { EarningsCalculator.rings(it.route.routeType) }
    val distance = shiftDistance(rows, mileage())
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onOpen, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, Color(0xFF30343D)), color = colors.surface) {
        Column(Modifier.padding(horizontal = 17.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Кольца за смену", Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Icon(Icons.Rounded.ChevronRight, "Открыть закрытые трассы", tint = colors.primary)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$rings / ${planned.takeIf { it > 0 } ?: "—"}", Modifier.weight(1f),
                    fontSize = 27.sp, fontWeight = FontWeight.ExtraBold, color = colors.primary)
                Icon(Icons.Rounded.Route, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text(distance.km?.let { "${formatRouteKm(it)} км" } ?: "— км",
                    fontSize = 21.sp, fontWeight = FontWeight.Bold)
            }
            Row(Modifier.fillMaxWidth().padding(top = 9.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat((if (planned > 0) planned else rings).coerceIn(1, 20)) { index ->
                    Box(Modifier.weight(1f).height(7.dp).background(
                        if (index < rings) colors.primary else Color(0xFF393E49), RoundedCornerShape(4.dp)))
                }
            }
            if (distance.known < distance.count) {
                Text("Километраж указан для ${distance.known} из ${distance.count} трасс",
                    color = colors.tertiary, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("Начислено" to formatKc(rows.sumOf { it.grossHellers }),
                    "Заказов" to rows.sumOf { it.factualOrders }.toString(),
                    "Чаевые" to formatKc(rows.sumOf { it.tipsHellers })).forEach { (name, value) ->
                    Column(Modifier.weight(if (name == "Заказов") .8f else 1.2f, fill = false)) {
                        Text(value, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Text(name, fontSize = 14.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ClosedRoutePicker(rows: List<RouteUiSummary>, selection: Long, onPick: (Long) -> Unit) {
    val position = rows.indexOfFirst { it.route.id == selection }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = position)
    LaunchedEffect(position) { state.scrollToItem(position) }
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(rows, key = { _, row -> row.route.id }) { index, row ->
            val selected = row.route.id == selection
            Surface(onClick = { onPick(row.route.id) }, shape = RoundedCornerShape(15.dp),
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) {
                Text("№${index+1} · ${routeTypeLabel(row.route.routeType)}", fontWeight = FontWeight.Bold,
                    fontSize = 16.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 13.dp))
            }
        }
    }
}

@Composable
internal fun ClosedRoutesScreen(repo: CourierRepository, vm: MainViewModel, developerUnlocked: Boolean,
                               onDeveloperUnlocked: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val reports by vm.reports.collectAsState()
    val days = remember(reports.data) {
        reports.data?.history.orEmpty().filter { it.shift.deletedAt == null }.flatMap { day ->
            day.routes.map {
                RouteUiSummary(it.route, it.clients, it.factualOrders, it.mergeGroups, it.tipsHellers,
                    it.baseHellers, it.regionBonusHellers, it.grossHellers)
            }.let { closedInShift(day.shift.id, it) }
        }.sortedWith(compareByDescending<RouteUiSummary> { it.route.finishedAt }.thenByDescending { it.route.id })
            .groupBy { it.route.routeDate }.toSortedMap(reverseOrder())
    }
    val list = rememberLazyListState()
    var selected by remember { mutableStateOf<Long?>(null) }
    val open = selected?.let { id -> days.values.asSequence().flatten().firstOrNull { it.route.id == id } }
    if (open != null) {
        RouteDetailScreen(repo, open, developerUnlocked, { selected = null }, onDeveloperUnlocked)
        return
    }
    val km = mileage()
    val colors = MaterialTheme.colorScheme
    val date = remember { DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ru")) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = list,
        contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { AppBackHeader("Закрытые трассы", onBack = onBack) }
        if (reports.error != null) item { Text(reports.error.orEmpty(), color = colors.error) }
        else if (reports.data == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (days.isEmpty()) item {
            Text("Здесь появятся трассы после сверки заказов и закрытия первой трассы.", color = colors.onSurfaceVariant)
        }
        days.forEach { (day, rows) ->
            item(key = "day-$day") {
                Text(LocalDate.parse(day).format(date), Modifier.padding(top = 10.dp),
                    fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            items(rows, key = { it.route.id }) { row ->
                val route = row.route
                Surface(onClick = { selected = route.id }, shape = RoundedCornerShape(20.dp), color = colors.surface) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${routeTypeLabel(route.routeType)} · ${warehouseLabel(route.warehouse)}",
                                Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                            Text("№${route.id}", color = colors.onSurfaceVariant)
                            Icon(Icons.Rounded.ChevronRight, null, tint = colors.primary)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatKc(row.grossHellers), Modifier.weight(1f), fontSize = 25.sp,
                                color = colors.primary, fontWeight = FontWeight.ExtraBold)
                            Text(km[route.id]?.let { "${formatRouteKm(it)} км" } ?: "Добавить км",
                                fontSize = 19.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                        }
                        val rings = EarningsCalculator.rings(route.routeType)
                        Text("${if (rings == 1) "1 кольцо" else "$rings кольца"}  ·  Заказов ${row.factualOrders}  ·  Чаевые ${formatKc(row.tipsHellers)}",
                            fontSize = 15.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
