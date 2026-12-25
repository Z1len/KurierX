package cz.courierledger.fuel

import org.junit.Assert.*
import org.junit.Test

class FinderPathTest {
    private val start = Geo(50.0, 14.0)
    private val stop = Geo(50.1, 14.1)
    private val depot = Geo(50.2, 14.2)
    private val station = Station("1", "EuroOil", "Test", "", Geo(50.15, 14.15))

    @Test fun drawingPreservesAllRemainingStopsAndWarehouse() {
        val choice = Suggestion(station, 1000.0, beforeStop = 1)
        val results = Finder.Results(listOf(choice), listOf(start, stop, depot))
        assertEquals(listOf(start, stop, station.point, depot), results.via(choice))
        assertEquals(listOf(start, station.point, stop, depot), results.via(choice.copy(beforeStop = 0)))
        assertEquals(listOf(start, stop, depot), results.path)
    }
    @Test fun nearbyMapOmitsUnresolvedStops() {
        val choice = Suggestion(station, 1000.0)
        val results = Finder.Results(listOf(choice), listOf(start))
        assertEquals(listOf(start, station.point), results.via(choice))
    }
}
