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

    data class Results(val items: List<Suggestion>, val warning: String? = null)

    fun search(start: Geo, end: Geo?, brands: Set<String>): Results {
        val stations = StationSearch.candidates(catalog, start, end, brands)
        require(stations.isNotEmpty()) { "Выбери сеть АЗС" }
        val points = listOfNotNull(start, end) + stations.map { it.point }
        val prefix = "https://router.project-osrm.org/table/v1/driving/" + points.joinToString(";") { it.coord() }
        val offset = if (end == null) 1 else 2
        val ids = stations.indices.joinToString(";") { (it + offset).toString() }
        try {
            val first = table(prefix, "0", if (end == null) ids else "1;$ids")
            val to = stations.indices.map { road(first, 0, it + offset - 1) }
            val ranked = if (end == null) StationSearch.rank(stations, to) else {
                val direct = road(first,0,0) ?: error("Нет прямого маршрута")
                val back = table(prefix, ids, "1")
                StationSearch.rank(stations, to, direct, stations.indices.map { road(back,it,0) })
            }
            if (ranked.isNotEmpty()) return Results(ranked)
        } catch (_: java.io.IOException) { /* Fall back locally. */ }
          catch (_: org.json.JSONException) { /* Unexpected or partial server response. */ }
          catch (_: IllegalStateException) { /* No route. */ }
        // Never present air distance as driving time or a station as 'en route' in fallback.
        val local = StationSearch.candidates(catalog,start,null,brands).map { Suggestion(it,start.meters(it.point)) }
        return Results(local, "Маршрутизация недоступна. Показываю ближайшие АЗС по прямой. Время заезда неизвестно.")
    }

    private fun road(json: JSONObject, row: Int, column: Int): Road? {
        val meters = json.optJSONArray("distances")?.optJSONArray(row)?.optDouble(column) ?: return null
        val seconds = json.optJSONArray("durations")?.optJSONArray(row)?.optDouble(column) ?: return null
        if (!meters.isFinite() || meters < 0 || !seconds.isFinite() || seconds < 0) return null
        return Road(meters,seconds)
    }

    private fun table(prefix: String, sources: String, destinations: String): JSONObject {
        val link = "$prefix?sources=$sources&destinations=$destinations&annotations=distance,duration"
        val conn = URL(link).openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 8_000
        conn.setRequestProperty("User-Agent","KurierX/2.5 (Android)")
        return try {
            check(conn.responseCode == 200)
            conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }.also { check(it.optString("code") == "Ok") }
        } finally { conn.disconnect() }
    }
}
