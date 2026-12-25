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

    @Test fun bestInsertionCanComeAfterTheFirstDelivery() {
        // Start, client, warehouse, A, B. The best detour is to A on the return leg.
        val roads = mapOf(
            (0 to 1) to Road(5000.0, 400.0), (1 to 2) to Road(4800.0, 380.0),
            (0 to 3) to Road(3500.0, 300.0), (3 to 1) to Road(6000.0, 500.0),
            (1 to 3) to Road(2300.0, 170.0), (3 to 2) to Road(3000.0, 240.0),
            (0 to 4) to Road(1000.0, 90.0), (4 to 1) to Road(4500.0, 380.0)
        )
        val run = StationSearch.rankPath(2, stations) { i, j -> roads[i to j] }
        assertEquals(Road(9800.0, 780.0), run.direct)
        assertEquals(listOf("1","2"), run.items.map { it.station.id })
        val best = run.items.first()
        assertEquals(1, best.beforeStop)
        assertEquals(7300.0, best.distance, 0.001)
        assertEquals(570.0, best.drivingSeconds!!, 0.001)
        assertEquals(330.0, best.addedSeconds!!, 0.001)
        assertEquals(500.0, best.extraMeters!!, 0.001)
        assertEquals(0, run.items.last().beforeStop)
    }

    @Test fun missingDirectLegCannotSilentlyShortenTheRing() {
        assertThrows(IllegalStateException::class.java) {
            StationSearch.rankPath(2, stations) { i, j ->
                if (i == 1 && j == 2) null else Road(10.0, 2.0)
            }
        }
        val run = StationSearch.rankPath(2, stations) { i, j ->
            if (i < 2 && j == i + 1) Road(50.0, 7.0) else null
        }
        assertTrue(run.items.isEmpty())
    }

    @Test fun repeatedAddressDoesNotDropNextLegOrDuplicateStations() {
        val run = StationSearch.rankPath(2, stations.take(1)) { i, j ->
            when (i to j) {
                0 to 1 -> Road(0.0, 0.0)
                1 to 2 -> Road(900.0, 50.0)
                0 to 3, 1 to 3 -> Road(500.0, 30.0)
                3 to 1, 3 to 2 -> Road(500.0, 30.0)
                else -> null
            }
        }
        assertEquals(1, run.items.single().beforeStop)
        assertEquals(310.0, run.items.single().addedSeconds!!, 0.001)
    }

    @Test fun candidateSelectionCoversRemoteLegOfRoundTrip() {
        val clustered = (1..55).map {
            Station("p$it","EuroOil","P","P",Geo(49.99,14.4 + it * 0.0001))
        }
        val far = Station("remote","RobinOil","R","R",Geo(50.95,14.4))
        val ring = listOf(here, Geo(51.0,14.4), here)
        val hits = StationSearch.corridor(clustered + far, ring, setOf("EuroOil", "RobinOil"))
        assertTrue(far in hits)
        assertTrue(hits.size <= 36)
        val robin = StationSearch.corridor(clustered + far + far, ring, setOf("RobinOil"))
        assertEquals(listOf(far), robin)
        assertEquals("14.40000,50.00000", here.coord())
    }
}
