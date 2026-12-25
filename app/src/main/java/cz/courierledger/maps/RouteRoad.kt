package cz.courierledger.maps

import cz.courierledger.fuel.Geo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import cz.courierledger.fuel.FinderCache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class RoadShape(val line: List<Geo>, val meters: Double)
internal object RouteRoad {
    private val lock = Mutex()
    // A small in-memory cache only. Never write the ordered list of stops to disk.
    private val recent = FinderCache<List<Geo>,RoadShape>(8,10 * 60_000L)
    private val slots = Mutex()
    internal val network by lazy {
        OkHttpClient.Builder().followRedirects(false)
            .connectTimeout(4,TimeUnit.SECONDS).callTimeout(10,TimeUnit.SECONDS).build()
    }
    fun cached(points: List<Geo>): RoadShape? = recent[points]
    private var lastRequest = 0L
    // Share request spacing with FuelFinder. A cache hit never waits behind a slow network call.
    internal suspend fun awaitSlot() {
        slots.withLock {
            delay((lastRequest + 1100L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            currentCoroutineContext().ensureActive()
            lastRequest = android.os.SystemClock.elapsedRealtime()
        }
    }

    suspend fun route(points: List<Geo>): RoadShape? = withContext(Dispatchers.IO) {
        if (points.size < 2) return@withContext null
        cached(points)?.let { return@withContext it }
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
                    awaitSlot()
                    val request = Request.Builder().url(url)
                        .header("User-Agent","KurierX/${cz.courierledger.BuildConfig.VERSION_NAME} (Android; github.com/Z1len/KurierX)").build()
                    val body = network.newCall(request).readForMap { it.body?.string() } ?: return@withContext null
                    val path = JSONObject(body).getJSONArray("routes").getJSONObject(0)
                    meters += path.getDouble("distance")
                    val coordinates = path.getJSONObject("geometry").getJSONArray("coordinates")
                    for (n in 0 until coordinates.length()) {
                        val pair = coordinates.getJSONArray(n)
                        line += Geo(pair.getDouble(1), pair.getDouble(0))
                    }
                }
                check(meters.isFinite() && meters >= 0 && line.size >= 2)
                RoadShape(line,meters).also { recent[points.toList()] = it }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }
}
