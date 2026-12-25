package cz.courierledger.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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
internal fun FinderScreen(routeAddress: String = "", routeStops: List<String> = emptyList(), warehouseAddress: String = "") {
    key(routeAddress, routeStops, warehouseAddress) {
        FinderContent(routeAddress, routeStops, warehouseAddress)
    }
}

@Composable
private fun FinderContent(routeAddress: String, routeStops: List<String>, warehouseAddress: String) {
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
    var consent by remember { mutableStateOf(false) }
    val waypoints = when (mode) {
        FuelMode.NEAR -> emptyList()
        FuelMode.SINGLE -> listOf(end)
        FuelMode.RUN -> if (returnToDepot) stops + depot else stops
    }
    fun reset() { result = null; error = null }
    fun runSearch() {
        if (busy) return
        reset()
        busy = true
        task = scope.launch {
            try {
                val point = if (origin.isBlank()) finder.locate() else withContext(Dispatchers.IO) { finder.resolve(origin) }
                val brands = buildSet {
                    if (euro) add("EuroOil")
                    if (robin) add("RobinOil")
                }
                result = finder.search(point, waypoints, brands)
            } catch (e: CancellationException) { throw e }
              catch (e: IllegalStateException) { error = e.message ?: "Проверь адреса и доступ к сети." }
              catch (_: Exception) { error = "Не удалось выполнить поиск. Проверь точку старта и интернет." }
            finally { busy = false }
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
    if (consent) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text("Рассчитать заезд по кольцу?") },
        text = { Text("Точек после старта · ${waypoints.size}. Адреса получит системный геокодер. Координаты старта, остановок и АЗС получит сервис OSRM. Имена, карго и чаевые не передаются. Можно выбрать только ближайшую АЗС в режиме «Рядом».") },
        confirmButton = { TextButton(onClick = { consent = false; locateAndSearch() }) { Text("Разрешить и найти") } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text("Отмена") } }
    )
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

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("FuelFinder", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
            Text(when (mode) {
                FuelMode.NEAR -> "Ближайшие заправки"
                FuelMode.SINGLE -> "По пути к одному адресу"
                FuelMode.RUN -> "От выбранной доставки до конца кольца"
            }, color = MaterialTheme.colorScheme.primary)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FuelMode.entries.filter { it != FuelMode.RUN || stops.isNotEmpty() }.forEach { option ->
                    FilterChip(selected = mode == option, onClick = { mode = option; reset() },
                        enabled = !busy, label = { Text(option.title) }, modifier = Modifier.weight(1f))
                }
            }
            OutlinedTextField(origin, { origin = it; reset() }, label = { Text("Старт · пусто для GPS") },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (mode == FuelMode.SINGLE) OutlinedTextField(end,{end = it; reset()},label = { Text("Куда едем") },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (mode == FuelMode.RUN) {
                TextButton(onClick = { edit = true }, enabled = !busy) {
                    Text("Проверить адреса  ·  ${waypoints.size}")
                }
                Text("Сначала  ·  ${stops.first()}", style = MaterialTheme.typography.bodyMedium)
                if (warehouseAddress.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Switch(checked = returnToDepot, onCheckedChange = { returnToDepot = it; reset() }, enabled = !busy)
                        Text("Учесть возврат на склад", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(euro, {euro = !euro; reset()}, { Text("EuroOil") }, enabled = !busy)
                FilterChip(robin, {robin = !robin; reset()}, { Text("RoBiN OIL") }, enabled = !busy)
            }
            Button(onClick = {
                if (mode == FuelMode.RUN) consent = true else locateAndSearch()
            }, enabled = !busy && (euro || robin) && waypoints.none { it.isBlank() },
                modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(if (busy) "Ищу АЗС…" else "Найти заправки") }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = { task?.cancel() }) { Text("Остановить поиск") }
            }
            Text("Адреса обрабатывает системный геокодер, координаты — OSRM. Каталог ČEPRO от 29.04.2026.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp))
            if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
        }
        val found = result
        if (found != null) {
            item {
                if (found.warning != null) Text(found.warning, color = MaterialTheme.colorScheme.tertiary)
                else Text(if (mode != FuelMode.NEAR) "Заезд с учётом 5 мин на заправку" else "По времени в пути",
                    fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MapProvider.entries.forEach { p -> FilterChip(provider == p, {provider = p}, {Text(p.label)}) }
                }
            }
            itemsIndexed(found.items.take(12), key = { _, row -> row.station.id }) { i, row ->
                val station = row.station
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text((if (station.brand == "RobinOil") "RoBiN OIL" else "EuroOil") + " · " + station.name,
                            fontWeight = FontWeight.Bold)
                        Text(station.address, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val delta = row.addedSeconds
                        val time = row.drivingSeconds
                        Text(when {
                            delta != null -> "+${mins(delta)}  ·  +${km(row.extraMeters ?: 0.0)}  ·  До АЗС ${km(row.distance)}"
                            time != null -> "${mins(time)}  ·  ${km(row.distance)}"
                            else -> "${km(row.distance)} по прямой"
                        }, fontWeight = FontWeight.Bold, color = if (i == 0) Color(0xFF66DEB3) else MaterialTheme.colorScheme.onSurface)
                        val leg = row.beforeStop
                        if (mode == FuelMode.RUN && leg != null) {
                            if (leg == 0) Text("Заехать сейчас перед первой точкой", color = MaterialTheme.colorScheme.primary)
                            else Text("Заехать после  ·  ${waypoints[leg - 1]}", color = MaterialTheme.colorScheme.primary)
                            Text(if (leg == stops.size) "Затем на склад" else "Дальше  ·  ${waypoints[leg]}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = {
                            val p = station.point
                            val link = when (provider) {
                                MapProvider.WAZE -> "https://waze.com/ul?ll=${p.lat},${p.lon}&navigate=yes"
                                MapProvider.GOOGLE_MAPS -> "https://www.google.com/maps/dir/?api=1&destination=${p.lat},${p.lon}&travelmode=driving"
                                MapProvider.MAPY_CZ -> "https://mapy.com/fnc/v1/showmap?center=${p.lon},${p.lat}&zoom=17&marker=true"
                            }
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(link))) }
                                .onFailure { error = "Навигатор недоступен" }
                        }) { Text("Только АЗС в ${provider.label}  ↗") }
                    }
                }
            }
        }
    }
}
