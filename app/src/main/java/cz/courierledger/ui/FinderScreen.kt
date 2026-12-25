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

@Composable
internal fun FinderScreen(routeAddress: String = "") {
    val context = LocalContext.current
    val finder = remember { Finder(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var along by remember { mutableStateOf(routeAddress.isNotBlank()) }
    var origin by remember { mutableStateOf("") }
    var end by remember { mutableStateOf(routeAddress) }
    var euro by remember { mutableStateOf(true) }
    var robin by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Finder.Results?>(null) }
    var provider by remember { mutableStateOf(AppSettings(context).mapProvider) }
    fun reset() { result = null; error = null }
    fun runSearch() {
        if (busy) return
        reset()
        busy = true
        scope.launch {
            try {
                val point = if (origin.isBlank()) finder.locate() else withContext(Dispatchers.IO) { finder.resolve(origin) }
                val brands = buildSet {
                    if (euro) add("EuroOil")
                    if (robin) add("RobinOil")
                }
                result = withContext(Dispatchers.IO) {
                    finder.search(point, if (along) finder.resolve(end) else null, brands)
                }
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { error = e.message ?: "Не удалось выполнить поиск. Попробуй ещё раз." }
            finally { busy = false }
        }
    }
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { p ->
        if (p[fine] == true || p[coarse] == true) runSearch()
        else error = "Можно указать адрес старта вручную."
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("FuelFinder", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
            Text(if (routeAddress.isBlank()) "Поиск АЗС" else "По пути к выбранной доставке", color = MaterialTheme.colorScheme.primary)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Рядом","По пути").forEachIndexed { index, name ->
                    FilterChip(selected = along == (index == 1), onClick = { along = index == 1; reset() },
                        enabled = !busy, label = { Text(name) }, modifier = Modifier.weight(1f))
                }
            }
            OutlinedTextField(origin, { origin = it; reset() }, label = { Text("Старт · пусто для GPS") },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (along) OutlinedTextField(end,{end = it; reset()},label = { Text("Куда едем") },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(euro, {euro = !euro; reset()}, { Text("EuroOil") }, enabled = !busy)
                FilterChip(robin, {robin = !robin; reset()}, { Text("RoBiN OIL") }, enabled = !busy)
            }
            Button(onClick = {
                if (origin.isBlank() && listOf(fine, coarse).none { ContextCompat.checkSelfPermission(context,it) == PackageManager.PERMISSION_GRANTED })
                    request.launch(arrayOf(fine,coarse)) else runSearch()
            }, enabled = !busy && (euro || robin) && (!along || end.isNotBlank()),
                modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(if (busy) "Ищу АЗС…" else "Найти заправки") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("При поиске координаты передаются в OSRM. Каталог ČEPRO от 29.04.2026.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp))
            if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
        }
        val found = result
        if (found != null) {
            item {
                if (found.warning != null) Text(found.warning, color = MaterialTheme.colorScheme.tertiary)
                else Text(if (along) "Дополнительное время с учётом 5 мин на заправку" else "По времени в пути",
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
                        TextButton(onClick = {
                            val p = station.point
                            val link = when (provider) {
                                MapProvider.WAZE -> "https://waze.com/ul?ll=${p.lat},${p.lon}&navigate=yes"
                                MapProvider.GOOGLE_MAPS -> "https://www.google.com/maps/dir/?api=1&destination=${p.lat},${p.lon}&travelmode=driving"
                                MapProvider.MAPY_CZ -> "https://mapy.com/fnc/v1/showmap?center=${p.lon},${p.lat}&zoom=17&marker=true"
                            }
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(link))) }
                                .onFailure { error = "Навигатор недоступен" }
                        }) { Text("Открыть в ${provider.label}  ↗") }
                    }
                }
            }
        }
    }
}
