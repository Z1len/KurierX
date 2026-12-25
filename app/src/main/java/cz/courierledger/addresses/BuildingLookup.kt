package cz.courierledger.addresses

import android.content.Context
import cz.courierledger.fuel.Finder
import cz.courierledger.fuel.Geo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import cz.courierledger.maps.readForMap
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.net.URLEncoder
import java.util.Locale
import cz.courierledger.fuel.FinderCache
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** OSM address nodes and their building footprints are usually separate objects in CZ. */
internal data class Footprint(val kind: Flag, val outline: List<Geo>) {
    fun contains(point: Geo): Boolean {
        if (outline.size < 4 || outline.first() != outline.last()) return false
        var inside = false
        for (i in 1 until outline.size) {
            val a = outline[i - 1]
            val b = outline[i]
            if ((a.lat > point.lat) != (b.lat > point.lat) &&
                point.lon < (b.lon - a.lon) * (point.lat - a.lat) / (b.lat - a.lat) + a.lon) inside = !inside
        }
        return inside
    }
}

internal data class BuildingResult(val point: Geo?, val type: Flag? = null, val failed: Boolean = false,
    val lift: Flag? = null, val source: String? = null)

// ČÚZK, RÚIAN MapServer, layer 3 (StavebniObjekt). Only explicit codes, never infer from height.
internal fun fromRuian(point: Geo, use: Int, lift: Int): BuildingResult? {
    val type = when (use) { 6 -> Flag.FLATS; 7 -> Flag.HOUSE; else -> return null }
    val elevator = if (type != Flag.FLATS) null else when (lift) { 1 -> Flag.LIFT; 2 -> Flag.NO_LIFT; else -> null }
    return BuildingResult(point, type, lift = elevator, source = "RÚIAN")
}

/** Short-lived memory cache for changing tabs. No route history is written to storage. */
internal class BuildingLookup {
    private val cache = FinderCache<String, BuildingResult>(256, 30 * 60_000L)
    private val resolving = Semaphore(4)
    private val network by lazy {
        OkHttpClient.Builder().followRedirects(false).connectTimeout(4,TimeUnit.SECONDS)
            .readTimeout(14,TimeUnit.SECONDS).build()
    }
    private val api = Mutex()
    private var next = 0L

    fun peek(address: String): BuildingResult? = cache[address] ?: Finder.cachedAddress(address)?.let {
        BuildingResult(it, AddressHints.inText(address))
    }

    suspend fun prepare(context: Context, address: String): BuildingResult = resolving.withPermit {
        peek(address)?.let { return@withPermit it }
        val point = try {
            withContext(Dispatchers.IO) {
                Finder(context.applicationContext).resolve(address)
            }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { null }
        BuildingResult(point, AddressHints.inText(address), point == null)
    }

    suspend fun lookup(context: Context, addresses: List<String>, onResult: (String, BuildingResult) -> Unit) {
        val pending = mutableMapOf<String, Geo>()
        // A slow street must not hold back the rest of the map. Publish each position
        // on the caller's dispatcher, before the optional building requests.
        coroutineScope {
            for (address in addresses.distinct()) launch {
                val value = prepare(context,address)
                ensureActive()
                onResult(address,value)
                if (value.point != null && value.type == null && cache[address] == null)
                    pending[address] = value.point
            }
        }
        // Resolve registered types first. A geocoder may return a point on the street,
        // outside the footprint. In that case try the matching address node in OSM.
        for (chunk in pending.entries.toList().chunked(25)) {
            currentCoroutineContext().ensureActive()
            val found = try {
                withContext(Dispatchers.IO) { ruian(chunk.associate { it.toPair() }) }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { emptyMap() }
            for ((address, result) in found) {
                pending.remove(address)
                cache.put(address, result)
                onResult(address, result)
            }
        }
        for (chunk in pending.entries.chunked(10)) {
            currentCoroutineContext().ensureActive()
            val received = try {
                api.withLock {
                    delay((next - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    try { withContext(Dispatchers.IO) { overpass(chunk.associate { it.toPair() }) } }
                    finally { next = android.os.SystemClock.elapsedRealtime() + 1500L }
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { null }
            for ((address, point) in chunk) {
                val result = BuildingResult(point, received?.get(address), received == null)
                if (received != null) cache.put(address, result)
                onResult(address, result)
            }
        }
    }

    private suspend fun ruian(points: Map<String, Geo>): Map<String, BuildingResult> {
        val coords = points.values.joinToString(",") { "[${it.coord()}]" }
        val geometry = """{"points":[$coords],"spatialReference":{"wkid":4326}}"""
        val endpoint = "https://ags.cuzk.gov.cz/arcgis/rest/services/RUIAN/MapServer/3/query"
        val body = "f=json&geometryType=esriGeometryMultipoint&inSR=4326&outSR=4326" +
            "&where=1%3D1&spatialRel=esriSpatialRelIntersects&returnGeometry=true" +
            "&outFields=zpusobvyuzitikod%2Cvybavenivytahemkod&geometry=" + URLEncoder.encode(geometry, "UTF-8")
        val response = post(endpoint, body, 6500)
        val features = response.getJSONArray("features")
        val hits = mutableMapOf<String, MutableList<BuildingResult>>()
        for (index in 0 until features.length()) {
            val row = features.getJSONObject(index)
            val a = row.getJSONObject("attributes")
            val use = a.optInt("zpusobvyuzitikod")
            if (use != 6 && use != 7) continue
            val rings = row.optJSONObject("geometry")?.optJSONArray("rings") ?: continue
            val shapes = List(rings.length()) { n ->
                val ring = rings.getJSONArray(n)
                Footprint(if (use == 6) Flag.FLATS else Flag.HOUSE, List(ring.length()) { i ->
                    val pos = ring.getJSONArray(i)
                    Geo(pos.getDouble(1),pos.getDouble(0))
                })
            }
            for ((address, point) in points) {
                if (shapes.count { it.contains(point) } % 2 == 0) continue
                val result = fromRuian(point, use, a.optInt("vybavenivytahemkod")) ?: continue
                hits.getOrPut(address) { mutableListOf() }.add(result)
            }
        }
        return hits.mapNotNull { (address, choices) ->
            choices.distinct().singleOrNull()?.let { address to it }
        }.toMap()
    }

    private suspend fun post(url: String, body: String, timeout: Int): JSONObject {
        val data = body.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val request = Request.Builder().url(url).post(data)
            .header("User-Agent","KurierX/${cz.courierledger.BuildConfig.VERSION_NAME} (Android; github.com/Z1len/KurierX)").build()
        val call = network.newCall(request)
        call.timeout().timeout(timeout.toLong(),TimeUnit.MILLISECONDS)
        val raw = call.readForMap { it.body?.string() } ?: error("Нет ответа сервиса зданий")
        return JSONObject(raw)
    }

    private suspend fun overpass(points: Map<String, Geo>): Map<String, Flag?> {
        val blocks = points.values.joinToString("") {
            val around = String.format(Locale.ROOT, "around:60,%.5f,%.5f", it.lat, it.lon)
            """way($around)["building"];node($around)["addr:housenumber"];"""
        }
        val query = "[out:json][timeout:12];($blocks);out geom;"
        val json = post("https://overpass-api.de/api/interpreter", "data=" + URLEncoder.encode(query,"UTF-8"), 14_000)
        check(!json.has("remark"))
        val items = json.getJSONArray("elements")
        val ways = mutableListOf<Footprint>()
        val direct = mutableListOf<Pair<Map<String,String>, Geo>>()
        for (i in 0 until items.length()) {
            val obj = items.getJSONObject(i)
            val data = obj.optJSONObject("tags") ?: continue
            val tags = data.keys().asSequence().associateWith { data.optString(it) }
            val geom = obj.optJSONArray("geometry")
            if (geom != null && geom.length() > 0) {
                val outline = List(geom.length()) { j -> geom.getJSONObject(j).geo() }
                AddressHints.kind(tags)?.let { ways += Footprint(it, outline) }
                if ("addr:housenumber" in tags) direct += tags to outline.first()
            } else if (obj.has("lat")) direct += tags to obj.geo()
        }
        return points.mapValues { (address, point) ->
            val matches = direct.filter { (tags, p) -> p.meters(point) < 100.0 && AddressHints.matches(address,tags) }
            val exact = matches.mapNotNull { AddressHints.kind(it.first) }.distinct()
            if (exact.isNotEmpty()) exact.singleOrNull()
            else {
                val nodes = if (matches.isNotEmpty()) matches.map { it.second } else listOf(point)
                ways.filter { way -> nodes.any { way.contains(it) } }.map { it.kind }.distinct().singleOrNull()
            }
        }
    }

    private fun JSONObject.geo() = Geo(getDouble("lat"),getDouble("lon"))
}
