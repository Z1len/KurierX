package cz.courierledger.ui

import org.junit.Assert.*
import org.junit.Test

class KurierUpdatesTest {
    @Test fun versionsAreComparedNumerically() {
        assertTrue(versionIsNewer("v2.5.1", "2.5.0"))
        assertTrue(versionIsNewer("v2.10.0", "2.9.9"))
        assertFalse(versionIsNewer("2.5.0", "2.5"))
        assertFalse(versionIsNewer("v2.4.2", "2.5.0"))
        assertFalse(versionIsNewer("2.6.0-beta", "2.5.1"))
    }
    @Test fun progressHandlesUnknownSizeAndLargeFiles() {
        assertEquals(50, downloadPercent(3_000_000_000, 6_000_000_000))
        assertEquals(100, downloadPercent(120, 100))
        assertEquals(0, downloadPercent(-1, 100))
        assertNull(downloadPercent(20, -1))
    }
}
