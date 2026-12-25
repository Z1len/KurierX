package cz.courierledger.addresses

import android.content.Context
import cz.courierledger.fuel.Finder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Explicit per-address lookup. No name, order data or notes go to Overpass. */
internal suspend fun lookupBuilding(context: Context, address: String): Flag? = withContext(Dispatchers.IO) {
    val point = Finder(context.applicationContext).resolve(address)
    val around = String.format(Locale.ROOT, "around:90,%.5f,%.5f", point.lat, point.lon)
    val query = """[out:json][timeout:8];nwr($around)["building"]["addr:housenumber"]["addr:street"];out tags 80;"""
    val link = "https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8")
    val conn = URL(link).openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 5_000
        conn.readTimeout = 11_000
        conn.setRequestProperty("User-Agent", "KurierX/2.5 (Android; github.com/Z1len/KurierX)")
        check(conn.responseCode == 200)
        val json = conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        check(!json.has("remark"))
        val items = json.getJSONArray("elements")
        (0 until items.length()).mapNotNull { i ->
            val t = items.optJSONObject(i)?.optJSONObject("tags") ?: return@mapNotNull null
            val keys = listOf("building", "addr:street", "addr:housenumber")
            AddressHints.building(address, keys.associateWith { t.optString(it) })
        }.distinct().singleOrNull()
    } finally { conn.disconnect() }
}
