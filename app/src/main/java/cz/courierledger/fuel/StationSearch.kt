package cz.courierledger.fuel

import kotlin.math.*

data class Geo(val lat: Double, val lon: Double) {
    init { require(lat in -90.0..90.0 && lon in -180.0..180.0) }
    fun coord() = String.format(java.util.Locale.US, "%.5f,%.5f", lon, lat)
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
                      val addedSeconds: Double? = null, val extraMeters: Double? = null,
                      val beforeStop: Int? = null)

data class RouteRanking(val items: List<Suggestion>, val direct: Road)

object StationSearch {
    const val STOP_SECONDS = 300
    const val LEGS_PER_REQUEST = 24
    private const val ROUTE_STATIONS = 36

    /** Give every leg a candidate before filling the shortlist. A straight line from
     * the first to the last stop would miss every outlying leg of a round trip. */
    fun corridor(all: List<Station>, path: List<Geo>, brands: Set<String>): List<Station> {
        require(path.size in 2..(LEGS_PER_REQUEST + 1))
        if (path.size == 2) return candidates(all, path.first(), path.last(), brands)
        val stations = all.filter { it.brand in brands }.distinctBy { it.id }
        if (stations.size <= ROUTE_STATIONS) return stations
        val distances = path.map { p -> stations.map { p.meters(it.point) } }
        val best = DoubleArray(stations.size) { Double.POSITIVE_INFINITY }
        val picks = linkedSetOf<Int>()
        for (i in 0 until path.lastIndex) {
            val leg = path[i].meters(path[i + 1])
            val closest = stations.indices.minByOrNull { j ->
                val extra = distances[i][j] + distances[i + 1][j] - leg
                best[j] = minOf(best[j], extra)
                extra
            }
            if (closest != null) picks.add(closest)
        }
        picks.addAll(stations.indices.sortedBy { distances.first()[it] }.take(5))
        picks.addAll(stations.indices.sortedBy { best[it] })
        return picks.take(ROUTE_STATIONS).map { stations[it] }
    }

    /** OSRM table layout is [start, delivery 1, …, delivery n, station 1, …].
     * Compare a station insertion against the same directed edge in the original
     * route. Preserve delivery order and include preceding legs in distance to fuel. */
    fun rankPath(stopCount: Int, stations: List<Station>, road: (Int, Int) -> Road?): RouteRanking {
        require(stopCount in 1..LEGS_PER_REQUEST)
        val choices = mutableListOf<Suggestion>()
        var meters = 0.0
        var seconds = 0.0
        val startOfStations = stopCount + 1
        for (leg in 0 until stopCount) {
            val direct = road(leg, leg + 1) ?: error("Не найден участок маршрута")
            val to = stations.indices.map { road(leg, startOfStations + it) }
            val from = stations.indices.map { road(startOfStations + it, leg + 1) }
            for (hit in rank(stations, to, direct, from)) {
                choices += hit.copy(distance = meters + hit.distance,
                    drivingSeconds = seconds + requireNotNull(hit.drivingSeconds), beforeStop = leg)
            }
            meters += direct.meters
            seconds += direct.seconds
        }
        return RouteRanking(bestPerStation(choices), Road(meters, seconds))
    }

    fun bestPerStation(items: List<Suggestion>): List<Suggestion> = items
        .sortedWith(compareBy<Suggestion> { it.addedSeconds ?: it.drivingSeconds }
            .thenBy { it.distance }.thenBy { it.beforeStop })
        .distinctBy { it.station.id }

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
