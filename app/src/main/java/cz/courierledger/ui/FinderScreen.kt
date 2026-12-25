package cz.courierledger.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import cz.courierledger.fuel.Suggestion
import cz.courierledger.fuel.StationSearch
import cz.courierledger.maps.DotType
import cz.courierledger.maps.MapDot
import cz.courierledger.maps.RouteRoad
import cz.courierledger.maps.RoadShape
import cz.courierledger.maps.StreetMap
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import cz.courierledger.addresses.AddressStore
import cz.courierledger.addresses.currentUid
import cz.courierledger.fuel.Finder
import cz.courierledger.settings.AppSettings
import cz.courierledger.settings.MapProvider
import kotlinx.coroutines.*
import kotlin.math.ceil
import java.util.Locale

private fun km(v: Double) = String.format(Locale("ru"), "%.1f км", v / 1000)
private fun mins(v: Double) = "${ceil(v / 60).toInt()} мин"

private enum class FuelMode(val title: String) {
    NEAR("Рядом"), SINGLE("По пути"), RUN("Кольцо")
}

@Composable
internal fun FinderScreen(
    routeAddress: String = "", routeStops: List<String> = emptyList(), warehouseAddress: String = "",
    onBack: (() -> Unit)? = null, stopNumbers: List<Int> = emptyList(), tripLabel: String = ""
) {
    key(routeAddress, routeStops, warehouseAddress) {
        FinderContent(routeAddress, routeStops, warehouseAddress, onBack, stopNumbers, tripLabel)
    }
}

@Composable
private fun FinderContent(
    routeAddress: String, routeStops: List<String>, warehouseAddress: String,
    onBack: (() -> Unit)?, stopNumbers: List<Int>, tripLabel: String
) {
    val context = LocalContext.current
    val finder = remember { Finder(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(when {
        routeStops.isNotEmpty() -> FuelMode.RUN
        routeAddress.isNotBlank() -> FuelMode.SINGLE
        else -> FuelMode.NEAR
    }) }
    var origin by remember { mutableStateOf("") }
    var end by remember { mutableStateOf(routeAddress.ifBlank { routeStops.firstOrNull().orEmpty() }) }
    var stops by remember { mutableStateOf(routeStops) }
    var depot by remember { mutableStateOf(warehouseAddress) }
    var returnToDepot by remember { mutableStateOf(warehouseAddress.isNotBlank()) }
    var euro by remember { mutableStateOf(true) }
    var robin by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var task by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Finder.Results?>(null) }
    var provider by remember { mutableStateOf(AppSettings(context).mapProvider) }
    var edit by remember { mutableStateOf(false) }
    val uid = currentUid()
    val addressStore = remember(context, uid) { AddressStore.get(context, uid) }
    val routeMaps by addressStore.mapsAllowed.collectAsState()
    var preview by remember { mutableStateOf<Finder.Results?>(null) }
    var filters by remember { mutableStateOf(false) }
    var otherStations by remember { mutableStateOf(false) }
    var maxKm by remember { mutableStateOf<Int?>(null) }
    var rangeMenu by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val waypoints = when (mode) {
        FuelMode.NEAR -> emptyList()
        FuelMode.SINGLE -> listOf(end)
        FuelMode.RUN -> if (returnToDepot) stops + depot else stops
    }
    fun reset() {
        preview = null
        result = null
        error = null
        selectedId = null
        otherStations = false
        expanded = false
    }
    fun stopSearch() {
        task?.cancel()
        task = null
        busy = false
        reset()
    }
    fun runSearch() {
        if (busy) return
        reset()
        filters = false
        busy = true
        task = scope.launch {
            try {
                val point = if (origin.isBlank()) finder.locate() else withContext(Dispatchers.IO) { finder.resolve(origin) }
                val brands = buildSet {
                    if (euro) add("EuroOil")
                    if (robin) add("RobinOil")
                }
                result = finder.search(point, waypoints, brands) { nearby ->
                    withContext(Dispatchers.Main.immediate) { preview = nearby }
                }
                selectedId = null
                expanded = false
            } catch (e: CancellationException) { throw e }
              catch (e: IllegalStateException) { error = e.message ?: "Проверь адреса и доступ к сети." }
              catch (_: Exception) { error = "Не удалось выполнить поиск. Проверь точку старта и интернет." }
            finally {
                // A cancelled IO request may finish after a new search has started.
                if (isActive) {
                    preview = null
                    busy = false
                }
            }
        }
    }
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { p ->
        if (p[fine] == true || p[coarse] == true) runSearch()
        else error = "Можно указать адрес старта вручную."
    }
    fun locateAndSearch() {
        if (origin.isBlank() && listOf(fine, coarse).none { ContextCompat.checkSelfPermission(context,it) == PackageManager.PERMISSION_GRANTED })
            request.launch(arrayOf(fine,coarse)) else runSearch()
    }
    if (edit) {
        var fields by remember { mutableStateOf(waypoints) }
        AlertDialog(
            onDismissRequest = { edit = false }, title = { Text("Остановки по порядку") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Правки применятся только к поиску АЗС. Можно ввести широту и долготу через запятую.",
                        style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(fields) { index, value ->
                            OutlinedTextField(value, { text ->
                                fields = fields.toMutableList().apply { set(index, text.take(220)) }
                            }, modifier = Modifier.fillMaxWidth(),
                                label = { Text(if (index == stops.size) "Склад" else "Точка ${index + 1}") })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = fields.none { it.isBlank() }, onClick = {
                    stops = fields.take(stops.size)
                    if (returnToDepot) depot = fields.last()
                    edit = false
                    reset()
                }) { Text("Применить") }
            },
            dismissButton = { TextButton(onClick = { edit = false }) { Text("Отмена") } }
        )
    }

    val found = result ?: preview
    val inRange = found?.items.orEmpty().filter { row -> maxKm?.let { row.distance <= it * 1000.0 } ?: true }
    val visible = inRange.take(12)
    val picked = visible.firstOrNull { it.station.id == selectedId } ?: visible.firstOrNull()
    val fromRun = stops.isNotEmpty()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val green = Color(0xFF53DEB2)
    val shape = RoundedCornerShape(14.dp)
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    fun openStation(row: Suggestion) {
        val p = row.station.point
        val link = when (provider) {
            MapProvider.WAZE -> "https://waze.com/ul?ll=${p.lat},${p.lon}&navigate=yes"
            MapProvider.GOOGLE_MAPS -> "https://www.google.com/maps/dir/?api=1&destination=${p.lat},${p.lon}&travelmode=driving"
            MapProvider.MAPY_CZ -> "https://mapy.com/fnc/v1/showmap?center=${p.lon},${p.lat}&zoom=17&marker=true"
        }
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
            .onFailure { error = "Навигатор недоступен" }
    }
    fun choose(row: Suggestion) {
        selectedId = row.station.id
        expanded = false
        otherStations = false
        scope.launch { list.animateScrollToItem(0) }
    }
    LaunchedEffect(found != null) { if (found != null) list.scrollToItem(0) }

    LazyColumn(
        Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "К трассе")
                }
                Text("FuelFinder", Modifier.weight(1f), fontSize = if (fromRun) 24.sp else 29.sp, fontWeight = FontWeight.Bold)
                FilledTonalIconButton(onClick = { filters = !filters }, enabled = !busy,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = if (filters) Color(0xFF46251B) else Color(0xFF1E2229))) {
                    Icon(Icons.Rounded.Tune, "Адреса и навигатор", tint = if (filters) accent else Color.White)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (fromRun) tripLabel.ifBlank { "ТРАССА  /  ${stops.size} ТОЧЕК" } else "ПОИСК АЗС",
                    Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent, letterSpacing = 1.sp)
                if (fromRun) FinderBadge("●   В пути")
                else Text("Отдельный поиск", fontSize = 12.sp, color = muted)
            }
        }
        if (!fromRun || filters) item {
            Row(Modifier.fillMaxWidth().background(Color(0xFF1A1D23), shape).padding(4.dp)) {
                FuelMode.entries.filter { it != FuelMode.RUN || fromRun }.forEach { option ->
                    val active = mode == option
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                            .background(if (active) Color(0xFF343842) else Color.Transparent)
                            .clickable(enabled = !busy) { if (!active) { mode = option; reset() } }
                            .height(42.dp), contentAlignment = Alignment.Center
                    ) {
                        Text(option.title, fontWeight = FontWeight.Bold,
                            color = if (active) Color.White else muted, fontSize = 13.sp)
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                BrandFilter("EuroOil", euro, !busy, Modifier.weight(1f)) { euro = !euro; reset() }
                BrandFilter("RoBiN OIL", robin, !busy, Modifier.weight(1.12f)) { robin = !robin; reset() }
                Box {
                    Surface(onClick = { rangeMenu = true }, enabled = !busy, shape = RoundedCornerShape(11.dp),
                        color = Color(0xFF1A1D23), border = BorderStroke(1.dp, Color(0xFF30343C))) {
                        Row(Modifier.height(40.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Speed, "Запас хода", Modifier.size(16.dp), tint = muted)
                            Text(maxKm?.let { "$it км" } ?: "∞ км", Modifier.padding(horizontal = 5.dp),
                                fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Icon(Icons.Rounded.ExpandMore, "Выбрать", Modifier.size(16.dp))
                        }
                    }
                    DropdownMenu(expanded = rangeMenu, onDismissRequest = { rangeMenu = false }) {
                        Text("Максимум до АЗС", Modifier.padding(14.dp), fontWeight = FontWeight.Bold)
                        listOf(null, 15, 25, 50, 85, 120, 200).forEach { limit ->
                            DropdownMenuItem(text = { Text(limit?.let { "$it км" } ?: "Без ограничения") },
                                onClick = { maxKm = limit; rangeMenu = false; selectedId = null; otherStations = false })
                        }
                    }
                }
            }
        }

        if (filters || found == null) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (filters || mode != FuelMode.RUN || origin.isNotBlank()) {
                    OutlinedTextField(origin, { origin = it; reset() }, label = { Text("Старт") },
                        placeholder = { Text("Текущее местоположение") },
                        leadingIcon = { Icon(Icons.Rounded.MyLocation, null, tint = accent) },
                        trailingIcon = if (origin.isNotBlank()) ({
                            IconButton(enabled = !busy, onClick = { origin = ""; reset() }) {
                                Icon(Icons.Rounded.Clear, "Использовать GPS")
                            }
                        }) else null,
                        enabled = !busy, singleLine = true, shape = shape, modifier = Modifier.fillMaxWidth())
                }
                if (mode == FuelMode.SINGLE) {
                    OutlinedTextField(end, { end = it; reset() }, label = { Text("Куда едем") },
                        leadingIcon = { Icon(Icons.Rounded.Place, null, tint = accent) },
                        enabled = !busy, singleLine = true, shape = shape, modifier = Modifier.fillMaxWidth())
                }
                if (mode == FuelMode.RUN) {
                    Surface(onClick = { edit = true }, enabled = !busy, shape = shape, color = Color(0xFF1B1F25)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Route, null, tint = accent)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text("Проверить адреса  ·  ${waypoints.size}", fontWeight = FontWeight.Bold)
                                Text("Сначала  ·  ${stops.first()}", style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                            Icon(Icons.Rounded.Edit, "Редактировать остановки", Modifier.size(18.dp), tint = muted)
                        }
                    }
                    if (warehouseAddress.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Учесть возврат на склад", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = returnToDepot, onCheckedChange = { returnToDepot = it; reset() }, enabled = !busy)
                        }
                    }
                }
                if (filters) {
                    Text("Навигатор", fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MapProvider.entries.forEach { p ->
                            FilterChip(provider == p, { provider = p }, { Text(p.label) })
                        }
                    }
                }
                if (mode == FuelMode.RUN) {
                    if (!routeMaps) Text("Карты трассы выключены. Нажатие разрешит онлайн-поиск только для этого запроса.",
                        style = MaterialTheme.typography.bodySmall, color = accent)
                    Text("При поиске системный геокодер получит адреса, OSRM — координаты старта, остановок и АЗС. Карта OpenStreetMap. Имена и карго не передаются.",
                        style = MaterialTheme.typography.bodySmall, color = muted)
                } else {
                    Text("Для GPS оставь старт пустым. Адреса обрабатывает системный геокодер, координаты — OSRM. Карта OpenStreetMap.",
                        style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Button(onClick = { locateAndSearch() }, enabled = !busy && (euro || robin) && waypoints.none { it.isBlank() },
                    shape = shape, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                    Icon(Icons.Rounded.LocalGasStation, null)
                    Spacer(Modifier.width(8.dp))
                    Text(when {
                        busy -> "Ищу АЗС…"
                        mode == FuelMode.RUN -> "Найти по кольцу"
                        mode == FuelMode.SINGLE -> "Найти по пути"
                        else -> "Найти рядом"
                    }, fontWeight = FontWeight.Bold)
                }
                if (!euro && !robin) Text("Выбери хотя бы одну сеть АЗС", color = accent)
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = { stopSearch() }) { Text("Остановить поиск") }
                }
                if (filters && found != null) TextButton(onClick = { filters = false }) { Text("К результатам") }
            }
        }
        error?.let { reason -> item { Text(reason, color = MaterialTheme.colorScheme.error) } }
        if (busy && found != null) {
            item {
                Text(if (mode == FuelMode.NEAR) "Считаю расстояния по дорогам…" else "Ищу заезд по маршруту…",
                    fontWeight = FontWeight.Bold)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Text("Пока показаны ближайшие АЗС по прямой.", color = muted, fontSize = 13.sp)
            }
            if (picked != null) item(key = "fuel-map") {
                FuelMap(found, visible, picked, expanded, { expanded = it }, ::choose)
                StationRow(picked, true, detour = false)
            }
            item { TextButton(onClick = { stopSearch() }) { Text("Остановить поиск") } }
        } else if (found != null) {
            found.warning?.let { warning -> item { Text(warning, color = MaterialTheme.colorScheme.tertiary) } }
            if (picked == null) {
                item {
                    Text(if (maxKm != null) "В пределах $maxKm км среди найденных АЗС нет подходящих."
                        else "Заправок не найдено. Измени параметры поиска.", color = muted)
                    if (maxKm != null) TextButton(onClick = { maxKm = null }) { Text("Показать без ограничения") }
                }
            } else {
                item(key = "fuel-map") {
                    FuelMap(found, visible, picked, expanded, { expanded = it }, ::choose)
                }
                if (picked.addedSeconds != null) {
                    item {
                        val leg = picked.beforeStop
                        val after = if (leg != null && leg > 0) stopNumbers.getOrNull(leg - 1) ?: leg else null
                        val heading = when {
                            mode == FuelMode.SINGLE -> "По пути к цели"
                            after == null -> "Перед доставкой №${stopNumbers.firstOrNull() ?: 1}"
                            else -> "После доставки №$after"
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(heading, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            FinderBadge("✓  По пути")
                        }
                        if (mode == FuelMode.RUN && leg != null) {
                            if (leg > 0) Text(waypoints[leg - 1], color = muted, fontSize = 13.sp)
                            Text(if (leg == stops.size) "Затем на склад" else "Дальше  ·  ${waypoints[leg]}",
                                color = muted, fontSize = 13.sp)
                        }
                    }
                    item {
                        Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF1E1E22),
                            border = BorderStroke(1.dp, Color(0xFF523527))) {
                            Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                                StationRow(picked, true, detour = true)
                                HorizontalDivider(color = Color(0xFF31343B))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    FuelMetric("+${km(picked.extraMeters ?: 0.0)}", "К маршруту")
                                    FuelMetric("${StationSearch.STOP_SECONDS / 60} мин", "Заправка")
                                    FuelMetric(km(picked.distance), "До АЗС")
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Schedule, null, Modifier.size(16.dp), tint = green)
                                    Text(" В ${mins(picked.addedSeconds)} включены заезд и заправка.",
                                        fontSize = 12.sp, lineHeight = 16.sp, color = muted)
                                }
                            }
                        }
                    }
                } else item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ближайшие АЗС", Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(if (picked.drivingSeconds != null) "По дороге" else "По прямой", fontSize = 12.sp, color = muted)
                    }
                }
                if (picked.addedSeconds == null || otherStations) {
                    val options = if (picked.addedSeconds == null) listOf(picked) + visible.filterNot { it == picked }.take(if (otherStations) 11 else 1)
                        else visible.filterNot { it == picked }
                    itemsIndexed(options, key = { _, row -> row.station.id }) { _, row ->
                        Column(Modifier.fillMaxWidth().clickable { if (picked == row) openStation(row) else choose(row) }) {
                            StationRow(row, row == picked, detour = row.addedSeconds != null)
                            HorizontalDivider(Modifier.padding(top = 12.dp), color = Color(0xFF292E36))
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (visible.size > (if (picked.addedSeconds != null) 1 else 2)) {
                            FilledTonalButton(onClick = {
                                otherStations = !otherStations
                                if (otherStations) scope.launch { list.animateScrollToItem(3) }
                            }, modifier = Modifier.heightIn(min = 54.dp), shape = shape,
                                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0xFF242930), contentColor = Color.White)) {
                                Text(if (otherStations) "Свернуть" else "Другие АЗС", fontWeight = FontWeight.Bold)
                            }
                        }
                        Button(onClick = { openStation(picked) }, shape = shape,
                            modifier = Modifier.weight(1f).heightIn(min = 54.dp), contentPadding = PaddingValues(8.dp)) {
                            Icon(Icons.Rounded.Navigation, null, Modifier.size(18.dp))
                            Text(" Открыть в ${provider.label}", fontWeight = FontWeight.Bold)
                        }
                    }
                    Text("Навигатор откроет только АЗС. Сменить навигатор можно в фильтрах.",
                        style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 10.dp))
                    TextButton(onClick = { filters = true; scope.launch { list.animateScrollToItem(0) } }) {
                        Icon(Icons.Rounded.MyLocation, null, Modifier.size(16.dp))
                        Text(if (origin.isBlank()) " От текущего местоположения" else " Старт · $origin")
                    }
                }
            }
        }
        item { Text("Каталог ČEPRO от 29.04.2026", style = MaterialTheme.typography.bodySmall, color = muted) }
    }
}

@Composable
private fun FinderBadge(text: String) {
    Text(text, color = Color(0xFF53DEB2), fontSize = 12.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.background(Color(0xFF112B25), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
}

@Composable
private fun BrandFilter(label: String, active: Boolean, enabled: Boolean, modifier: Modifier, toggle: () -> Unit) {
    Surface(onClick = toggle, enabled = enabled, modifier = modifier, shape = RoundedCornerShape(11.dp),
        color = if (active) Color(0xFF371F17) else Color(0xFF1A1D23),
        border = BorderStroke(1.dp, if (active) Color(0xFF7C3A23) else Color(0xFF30343C))) {
        Row(Modifier.height(40.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            if (active) Icon(Icons.Rounded.Check, "Выбрано", Modifier.size(16.dp), tint = tint)
            Text(" $label", fontSize = 12.sp, color = tint, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun FuelMetric(value: String, title: String) {
    Column {
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StationRow(row: Suggestion, selected: Boolean, detour: Boolean) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF92C2FF)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val station = row.station
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).background(tint.copy(alpha = .11f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.LocalGasStation, null, tint = tint)
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            val brand = if (station.brand == "RobinOil") "RoBiN OIL" else "EuroOil"
            Text("$brand · ${station.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(station.address, color = muted, maxLines = if (selected) 3 else 2, overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp, lineHeight = 16.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            if (detour && row.addedSeconds != null) {
                Text("+${mins(row.addedSeconds)}", color = Color(0xFF53DEB2), fontWeight = FontWeight.Bold)
                if (!selected) Text(km(row.distance), fontSize = 12.sp, color = muted)
            } else {
                Text(km(row.distance), fontWeight = FontWeight.Bold)
                Text(row.drivingSeconds?.let(::mins) ?: "по прямой", color = muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun FuelMap(
    result: Finder.Results, rows: List<Suggestion>, selected: Suggestion,
    expanded: Boolean, onExpanded: (Boolean) -> Unit, choose: (Suggestion) -> Unit
) {
    val pins = listOf(selected) + rows.filterNot { it == selected }.take(2)
    val route = result.via(selected)
    val showRoad = selected.addedSeconds != null && result.warning == null
    var shape by remember(route, showRoad) {
        mutableStateOf<RoadShape?>(if (showRoad) RouteRoad.cached(route) else null)
    }
    var routing by remember(route, showRoad) { mutableStateOf(showRoad && shape == null) }
    LaunchedEffect(route, showRoad) {
        if (showRoad && shape == null) {
            shape = RouteRoad.route(route)
            routing = false
        }
    }
    val dots = buildList {
        add(MapDot(result.path.first(), "", DotType.START))
        for (row in pins) {
            val label = row.addedSeconds?.let { "+${mins(it)}" } ?: km(row.distance)
            add(MapDot(row.station.point, label, DotType.STATION, active = row == selected))
        }
    }
    StreetMap(
        dots, shape?.line ?: if (showRoad) route else emptyList(),
        Modifier.fillMaxWidth().height(226.dp), online = true, dashed = shape == null,
        caption = when {
            routing -> "Уточняю дорогу…"
            showRoad && shape == null -> "Схема заезда"
            result.warning != null -> "По прямой"
            else -> ""
        },
        expanded = expanded, onExpanded = onExpanded,
        onDot = { index -> pins.getOrNull(index - 1)?.let(choose) }
    )
}
