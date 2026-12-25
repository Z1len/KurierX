package cz.courierledger.trips

import org.junit.Assert.*
import org.junit.Test

class ArrivalFilterTest {
    @Test fun onlyRecentMeasurementsFromThisTrip() {
        val start = 100_000L
        assertTrue(usableArrivalFix(start, start, 160_000L, 120.0))
        assertFalse(usableArrivalFix(start, start - 1, start, 1.0))
        assertFalse(usableArrivalFix(start, start, 160_001L, 1.0))
        assertFalse(usableArrivalFix(start, start + 1, start, 1.0))
        assertFalse(usableArrivalFix(start, start, start, Double.NaN))
        assertFalse(usableArrivalFix(start, start, start, 121.0))
    }

    @Test fun abandonedTripsDoNotKeepGpsRunning() {
        val start = 230_000L
        assertTrue(canMonitorArrival(start, start))
        assertTrue(canMonitorArrival(start, start + 43_199_999L))
        assertFalse(canMonitorArrival(start, start + 43_200_000L))
        assertFalse(canMonitorArrival(start, start - 1))
        assertFalse(canMonitorArrival(0, 0))
    }
}
