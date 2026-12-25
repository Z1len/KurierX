package cz.courierledger.fuel

import kotlin.math.*

data class Geo(val lat: Double, val lon: Double) {
    init { require(lat in -90.0..90.0 && lon in -180.0..180.0) }
    fun coord() = "$lon,$lat"
    fun meters(other: Geo): Double {
        val x = Math.toRadians(other.lat - lat)
        val y = Math.toRadians(other.lon - lon)
        val a = sin(x / 2).pow(2) + cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) * sin(y/2).pow(2)
        return 12_742_000.0 * asin(sqrt(a.coerceIn(0.0,1.0)))
    }
}
data class Station(val id: String, val brand: String, val name: String, val address: String, val point: Geo)
data class Road(val meters: Double, val seconds: Double) {
    init { require(meters.isFinite() && seconds.isFinite() && meters >= 0 && seconds >= 0) }
}
data class Suggestion(val station: Station, val distance: Double, val drivingSeconds: Double? = null,
                      val addedSeconds: Double? = null, val extraMeters: Double? = null)

object StationSearch {
    const val STOP_SECONDS = 300
    /** Straight-line geometry generates candidates only. Mix nearby stations with the
     * best candidates across the full corridor to avoid crowding out rural stops. */
    fun candidates(all: List<Station>, origin: Geo, destination: Geo?, brands: Set<String>): List<Station> {
        val chosen = all.filter { it.brand in brands }.distinctBy { it.id }
        val nearest = chosen.sortedBy { origin.meters(it.point) }
        if (destination == null) return nearest.take(24)
        val along = chosen.sortedBy { origin.meters(it.point) + destination.meters(it.point) }
        return (along.take(32) + nearest.take(8)).distinctBy { it.id }
    }
    fun rank(candidates: List<Station>, first: List<Road?>, direct: Road? = null,
             second: List<Road?>? = null): List<Suggestion> {
        require(first.size == candidates.size)
        if (second != null) require(direct != null && second.size == candidates.size)
        return candidates.mapIndexedNotNull { i, station ->
            val to = first[i] ?: return@mapIndexedNotNull null
            if (second == null) return@mapIndexedNotNull Suggestion(station, to.meters, to.seconds)
            val back = second[i] ?: return@mapIndexedNotNull null
            val base = requireNotNull(direct)
            Suggestion(station, to.meters, to.seconds,
                (to.seconds + back.seconds - base.seconds).coerceAtLeast(0.0) + STOP_SECONDS,
                (to.meters + back.meters - base.meters).coerceAtLeast(0.0))
        }.sortedWith(compareBy<Suggestion> { it.addedSeconds ?: it.drivingSeconds }.thenBy { it.distance })
    }
}
