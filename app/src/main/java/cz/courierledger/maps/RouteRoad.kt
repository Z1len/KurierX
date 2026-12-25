package cz.courierledger.maps

import cz.courierledger.fuel.Geo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal data class RoadShape(val line: List<Geo>, val meters: Double)
internal object RouteRoad {
    private val lock = Mutex()
    // A small in-memory cache only. Never write the ordered list of stops to disk.
    private val recent = linkedMapOf<List<Geo>,RoadShape>()
    private var lastRequest = 0L
    suspend fun route(points: List<Geo>): RoadShape? = withContext(Dispatchers.IO) {
        if (points.size < 2) return@withContext null
        lock.withLock {
            recent[points]?.let { return@withContext it }
            try {
                var meters = 0.0
                val line = mutableListOf<Geo>()
                for (i in 0 until points.lastIndex step 55) {
                    ensureActive()
                    val batch = points.subList(i, minOf(i+56, points.size))
                    val coords = batch.joinToString(";") { it.coord() }
                    val url = "https://router.project-osrm.org/route/v1/driving/$coords?overview=simplified&geometries=geojson&steps=false"
                    delay((lastRequest + 1100L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    lastRequest = android.os.SystemClock.elapsedRealtime()
                    val http = URL(url).openConnection() as HttpURLConnection
                    val path = try {
                        http.apply {
                            useCaches = false
                            instanceFollowRedirects = false
                            connectTimeout = 5000
                            readTimeout = 9000
                            setRequestProperty("User-Agent","KurierX/2.5.1 (Android; github.com/Z1len/KurierX)")
                        }
                        check(http.responseCode == 200)
                        http.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                            .getJSONArray("routes").getJSONObject(0)
                    } finally { http.disconnect() }
                    meters += path.getDouble("distance")
                    val coordinates = path.getJSONObject("geometry").getJSONArray("coordinates")
                    for (n in 0 until coordinates.length()) {
                        val pair = coordinates.getJSONArray(n)
                        line += Geo(pair.getDouble(1), pair.getDouble(0))
                    }
                }
                check(meters.isFinite() && meters >= 0 && line.size >= 2)
                if (recent.size >= 4) recent.remove(recent.keys.first())
                RoadShape(line,meters).also { recent[points] = it }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }
}
