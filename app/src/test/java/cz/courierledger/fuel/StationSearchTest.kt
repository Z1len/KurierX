package cz.courierledger.fuel

import org.junit.Assert.*
import org.junit.Test

class StationSearchTest {
    private val here = Geo(50.0,14.4)
    private val stations = listOf(
        Station("1","EuroOil","A","A",Geo(50.01,14.4)),
        Station("2","RobinOil","B","B",Geo(50.03,14.4))
    )

    @Test fun nearbyRankUsesRoadTime() {
        val ranked = StationSearch.rank(stations,listOf(Road(3000.0,500.0),Road(5000.0,300.0)))
        assertEquals("2",ranked.first().station.id)
        assertNull(ranked.first().addedSeconds)
    }

    @Test fun detourIncludesRefuellingExactlyOnce() {
        val options = StationSearch.rank(stations,listOf(Road(2500.0,400.0),Road(5200.0,500.0)),
            Road(10000.0,900.0),listOf(null,Road(6000.0,520.0)))
        assertEquals("2",options.single().station.id)
        assertEquals(420.0,options.single().addedSeconds!!,0.001)
        assertEquals(1200.0,options.single().extraMeters!!,0.001)
    }

    @Test fun supportsBothBrandsAndOnlySelectedBrands() {
        assertEquals(listOf(stations.last()),StationSearch.candidates(stations,here,null,setOf("RobinOil")))
        assertEquals(2,StationSearch.candidates(stations+stations,here,Geo(50.1,14.4),setOf("EuroOil","RobinOil")).size)
        assertTrue(StationSearch.candidates(stations,here,null,emptySet()).isEmpty())
    }

    @Test fun missingDurationsAndDistancesAreNotZero() {
        assertTrue(StationSearch.rank(stations,listOf(null,null)).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { Road(0.0,Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { Road(-1.0,0.0) }
    }
}
