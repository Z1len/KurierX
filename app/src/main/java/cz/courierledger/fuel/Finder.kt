package cz.courierledger.fuel

import android.content.Context
import android.location.Geocoder
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import cz.courierledger.maps.RouteRoad
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import cz.courierledger.maps.readForMap
import okhttp3.Request
import java.util.Locale
import kotlin.coroutines.resume

internal suspend fun resolveStops(stops: List<String>, resolve: (String) -> Geo): List<Geo> = coroutineScope {
    // The next address starts as soon as any of the three workers is free.
    val workers = Semaphore(3)
    val resolved = stops.map { it.trim() }.distinct().map { address ->
        async(Dispatchers.IO) {
            address to workers.withPermit {
                try { resolve(address) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        }
    }.awaitAll().toMap()
    val invalid = stops.indices.filter { resolved[stops[it].trim()] == null }
    if (invalid.isNotEmpty()) {
        val indices = invalid.joinToString(", ") { (it + 1).toString() }
        error("Не удалось определить точки № $indices. Проверь город, дом и интернет или введи координаты.")
    }
    stops.map { requireNotNull(resolved[it.trim()]) }
}

class Finder(private val context: Context) {
    companion object {
        private val addresses = FinderCache<String, Geo>(256, 30 * 60_000L)
        private val searches = FinderCache<SearchKey, Results>(6, 3 * 60_000L)
        private val stations = FinderCache<String, List<Station>>(1, Long.MAX_VALUE)
        internal fun cachedAddress(query: String): Geo? = addresses[query.trim()]
    }

    private fun catalog() = stations.load("stations.json") {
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
        return addresses.load(query.trim()) {
            val point = Geocoder(context, Locale("cs","CZ")).getFromLocationName(query.trim(),1)?.firstOrNull()
                ?: error("Адрес не найден. Уточни город или введи широту, долготу.")
            Geo(point.latitude,point.longitude)
        }
    }

    data class Fix(val point: Geo, val accuracy: Double, val time: Long)
    private fun providers(manager: LocationManager): List<String> {
        val enabled = manager.getProviders(true)
        return listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { it in enabled }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun currentFix(manager: LocationManager, provider: String): Fix? {
        return try {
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
    }

    // Fuel search only. Avoid waiting up to seven seconds per unavailable provider.
    @android.annotation.SuppressLint("MissingPermission")
    suspend fun locate(): Geo = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(LocationManager::class.java) ?: error("Нет службы геолокации")
        val enabled = providers(manager)
        val instant = android.os.SystemClock.elapsedRealtimeNanos()
        val recent = enabled.mapNotNull { provider ->
            try { manager.getLastKnownLocation(provider) }
            catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
        }.filter { it.hasAccuracy() && it.accuracy <= 65f && instant - it.elapsedRealtimeNanos in 0L..6_000_000_000L }
            .maxByOrNull { it.elapsedRealtimeNanos }
        if (recent != null) return@withContext Geo(recent.latitude, recent.longitude)
        val replies = Channel<Fix?>(enabled.size)
        val jobs = enabled.map { provider -> launch { replies.send(currentFix(manager, provider)) } }
        try {
            var fallback: Fix? = null
            repeat(enabled.size) {
                val fix = replies.receive() ?: return@repeat
                if (fix.accuracy <= 100.0) return@withContext fix.point
                if (fix.accuracy < (fallback?.accuracy ?: Double.MAX_VALUE) || fallback == null) fallback = fix
            }
            fallback?.point ?: error("Нет GPS. Включи геолокацию или введи точку старта.")
        } finally {
            jobs.forEach { it.cancel() }
            replies.cancel()
        }
    }

    // Preserve the warehouse monitor's own ordered provider and accuracy checks.
    suspend fun locateFix(accept: (Fix) -> Boolean = { true }): Fix {
        val manager = context.getSystemService(LocationManager::class.java) ?: error("Нет службы геолокации")
        for (provider in providers(manager)) {
            val result = currentFix(manager, provider)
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

    /** Empty stops means nearby. A long run is partitioned at delivery boundaries,
     * so that no segment disappears or gets counted twice. */
    suspend fun search(start: Geo, stops: List<String>, brands: Set<String>,
        onPreview: suspend (Results) -> Unit = {}): Results = withContext(Dispatchers.IO) {
        require(brands.isNotEmpty()) { "Выбери сеть АЗС" }
        val key = SearchKey.create(start, stops, brands)
        searches[key]?.let { return@withContext it }
        val catalog = catalog()
        val nearby = StationSearch.candidates(catalog, start, null, brands)
        val local = Results(nearby.map { Suggestion(it, start.meters(it.point)) }, listOf(start))
        // Publish the local shortlist before any address or routing network call.
        onPreview(local)
        fun fallback(reason: String) = local.copy(
            warning = "$reason Показываю ближайшие АЗС по прямой. Время заезда неизвестно.")
        val destinations = try {
            resolveStops(stops, ::resolve)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            return@withContext fallback(e.message ?: "Проверь адреса.")
        }
        try {
            if (destinations.isEmpty()) {
                val json = table(listOf(start) + nearby.map { it.point }, nearbyOnly = true)
                val ranked = StationSearch.rank(nearby, nearby.indices.map { road(json, 0, it + 1) })
                if (ranked.isNotEmpty()) return@withContext Results(ranked, listOf(start)).also { searches[key] = it }
            } else {
                val all = mutableListOf<Suggestion>()
                var previous = start
                var distance = 0.0
                var seconds = 0.0
                var visited = 0
                for (chunk in destinations.chunked(StationSearch.LEGS_PER_REQUEST)) {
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
                if (all.isNotEmpty()) return@withContext Results(StationSearch.bestPerStation(all), listOf(start) + destinations).also { searches[key] = it }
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

    private suspend fun table(points: List<Geo>, nearbyOnly: Boolean = false): JSONObject {
        val coordinates = points.joinToString(";") { it.coord() }
        val sources = if (nearbyOnly) "&sources=0" else ""
        val link = "https://router.project-osrm.org/table/v1/driving/$coordinates?annotations=distance,duration$sources"
        RouteRoad.awaitSlot()
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(link)
            .header("User-Agent","KurierX/2.5.3 (Android; github.com/Z1len/KurierX)").build()
        val body = RouteRoad.network.newCall(request).readForMap { it.body?.string() }
            ?: error("Маршрутизация недоступна.")
        return JSONObject(body).also { check(it.optString("code") == "Ok") }
    }
}
