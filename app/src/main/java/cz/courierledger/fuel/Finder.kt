package cz.courierledger.fuel

import android.content.Context
import android.location.Geocoder
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

class Finder(private val context: Context) {
    private val catalog by lazy {
        val json = context.assets.open("stations.json").bufferedReader().use { JSONObject(it.readText()) }
        val rows = json.getJSONArray("stations")
        List(rows.length()) { i ->
            val s = rows.getJSONObject(i)
            Station(s.getString("id"), s.getString("brand"), s.getString("name"), s.getString("address"),
                Geo(s.getDouble("lat"), s.getDouble("lon")))
        }
    }

    @Suppress("DEPRECATION")
    fun resolve(query: String): Geo {
        val pair = query.trim().split(',').map { it.trim().toDoubleOrNull() }
        if (pair.size == 2 && pair.all { it != null }) return Geo(pair.first()!!, pair.last()!!)
        require(query.isNotBlank()) { "Укажи адрес или координаты" }
        val point = Geocoder(context, Locale("cs","CZ")).getFromLocationName(query.trim(),1)?.firstOrNull()
            ?: error("Адрес не найден. Уточни город или введи широту, долготу.")
        return Geo(point.latitude,point.longitude)
    }

    data class Fix(val point: Geo, val accuracy: Double, val time: Long)
    suspend fun locate(): Geo = locateFix().point

    @android.annotation.SuppressLint("MissingPermission")
    suspend fun locateFix(accept: (Fix) -> Boolean = { true }): Fix {
        val manager = context.getSystemService(LocationManager::class.java) ?: error("Нет службы геолокации")
        val enabled = manager.getProviders(true)
        val providers = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { it in enabled }
        for (provider in providers) {
            val result = try {
                withTimeoutOrNull(7_000L) {
                    suspendCancellableCoroutine<Fix?> { c ->
                        val signal = CancellationSignal()
                        c.invokeOnCancellation { signal.cancel() }
                        LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) { point ->
                            if (c.isActive) c.resume(point?.let {
                                Fix(Geo(it.latitude,it.longitude),if (it.hasAccuracy()) it.accuracy.toDouble() else Double.POSITIVE_INFINITY,it.time)
                            })
                        }
                    }
                }
            } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
            if (result != null && accept(result)) return result
        }
        error("Нет GPS. Включи геолокацию или введи точку старта.")
    }

    data class Results(
        val items: List<Suggestion>, val path: List<Geo>, val warning: String? = null
    ) {
        // Keep the original stop sequence, including the return to depot when requested.
        fun via(choice: Suggestion): List<Geo> {
            if (path.isEmpty()) return emptyList()
            val leg = choice.beforeStop
            if (leg == null) return listOf(path.first(), choice.station.point)
            if (leg !in 0 until path.lastIndex) return emptyList()
            return path.toMutableList().apply { add(leg + 1, choice.station.point) }
        }
    }

    // Search-screen lifetime only. Never persist or log the delivery list.
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Geo>()

    private suspend fun resolveStops(stops: List<String>): List<Geo> {
        val missing = stops.map { it.trim() }.distinct().filterNot { cache.containsKey(it) }
        for (group in missing.chunked(3)) {
            currentCoroutineContext().ensureActive()
            coroutineScope {
                group.map { address ->
                    async(Dispatchers.IO) {
                        try {
                            cache[address] = resolve(address)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Collect all unresolved rows for one correction pass.
                        }
                    }
                }.awaitAll()
            }
        }
        val invalid = stops.indices.filter { !cache.containsKey(stops[it].trim()) }
        if (invalid.isNotEmpty()) {
            val indices = invalid.joinToString(", ") { (it + 1).toString() }
            error("Не удалось определить точки № $indices. Проверь город, дом и интернет или введи координаты.")
        }
        return stops.map { cache.getValue(it.trim()) }
    }

    /** Empty stops means nearby. A long run is partitioned at delivery boundaries,
     * so that no segment disappears or gets counted twice. */
    suspend fun search(start: Geo, stops: List<String>, brands: Set<String>): Results = withContext(Dispatchers.IO) {
        require(brands.isNotEmpty()) { "Выбери сеть АЗС" }
        val nearby = StationSearch.candidates(catalog, start, null, brands)
        fun fallback(reason: String): Results {
            val local = nearby.map { Suggestion(it, start.meters(it.point)) }
            return Results(local, listOf(start), "$reason Показываю ближайшие АЗС по прямой. Время заезда неизвестно.")
        }
        val destinations = try {
            resolveStops(stops)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            return@withContext fallback(e.message ?: "Проверь адреса.")
        }
        try {
            if (destinations.isEmpty()) {
                val json = table(listOf(start) + nearby.map { it.point }, nearbyOnly = true)
                val ranked = StationSearch.rank(nearby, nearby.indices.map { road(json, 0, it + 1) })
                if (ranked.isNotEmpty()) return@withContext Results(ranked, listOf(start))
            } else {
                val all = mutableListOf<Suggestion>()
                var previous = start
                var distance = 0.0
                var seconds = 0.0
                var visited = 0
                for (chunk in destinations.chunked(StationSearch.LEGS_PER_REQUEST)) {
                    if (visited > 0) delay(1100L)
                    currentCoroutineContext().ensureActive()
                    val path = listOf(previous) + chunk
                    val stations = StationSearch.corridor(catalog, path, brands)
                    val json = table(path + stations.map { it.point })
                    val block = StationSearch.rankPath(chunk.size, stations) { i, j -> road(json, i, j) }
                    for (s in block.items) {
                        all += s.copy(beforeStop = visited + requireNotNull(s.beforeStop),
                            distance = distance + s.distance, drivingSeconds = seconds + requireNotNull(s.drivingSeconds))
                    }
                    previous = chunk.last()
                    visited += chunk.size
                    distance += block.direct.meters
                    seconds += block.direct.seconds
                }
                if (all.isNotEmpty()) return@withContext Results(StationSearch.bestPerStation(all), listOf(start) + destinations)
            }
        } catch (e: CancellationException) { throw e }
          catch (_: java.io.IOException) { /* Network unavailable. */ }
          catch (_: org.json.JSONException) { /* Invalid server response. */ }
          catch (_: IllegalStateException) { /* Missing road. */ }

        // Never label a straight-line result as a drivable detour.
        fallback("Маршрутизация недоступна.")
    }

    private fun road(json: JSONObject, row: Int, column: Int): Road? {
        val meters = json.optJSONArray("distances")?.optJSONArray(row)?.optDouble(column) ?: return null
        val seconds = json.optJSONArray("durations")?.optJSONArray(row)?.optDouble(column) ?: return null
        if (!meters.isFinite() || meters < 0 || !seconds.isFinite() || seconds < 0) return null
        return Road(meters,seconds)
    }

    private fun table(points: List<Geo>, nearbyOnly: Boolean = false): JSONObject {
        val coordinates = points.joinToString(";") { it.coord() }
        val sources = if (nearbyOnly) "&sources=0" else ""
        val link = "https://router.project-osrm.org/table/v1/driving/$coordinates?annotations=distance,duration$sources"
        val conn = URL(link).openConnection() as HttpURLConnection
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 5_000
        conn.readTimeout = 8_000
        conn.setRequestProperty("User-Agent","KurierX/2.5.1 (Android; github.com/Z1len/KurierX)")
        return try {
            check(conn.responseCode == 200)
            conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }.also { check(it.optString("code") == "Ok") }
        } finally { conn.disconnect() }
    }
}
