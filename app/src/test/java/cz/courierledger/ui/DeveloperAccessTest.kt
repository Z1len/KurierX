package cz.courierledger.ui

import org.junit.Assert.*
import org.junit.Test

class DeveloperAccessTest {
    @Test fun numericInputPreservesLeadingZerosAndStopsAtSix() {
        assertEquals("001234", pinDigits("00 12-34x56"))
        assertEquals("", pinDigits("abc +-.,"))
    }

    @Test fun protectedActionOnlyOpensTheOriginalConfirmationOnce() {
        val gate = DeveloperAccess()
        val events = mutableListOf<String>()
        gate.request(false, "shift") { events += "show shift confirmation" }
        val request = checkNotNull(gate.pending)
        gate.request(false, "client") { fail("second tap replaced the pending shift") }
        assertSame(request, gate.pending)
        assertTrue(events.isEmpty())
        gate.accept(request) { events += "unlock" }
        gate.accept(request) { fail("late biometric result") }
        assertEquals(listOf("unlock", "show shift confirmation"), events)
        assertNull(gate.pending)
    }

    @Test fun cancellationDiscardsTheActionAndRejectsLateResponses() {
        val gate = DeveloperAccess()
        gate.request(false, "shift") { fail("cancelled action") }
        val old = checkNotNull(gate.pending)
        gate.dismiss(old)
        assertNull(gate.pending)
        gate.request(false, "mileage") { fail("unrelated action") }
        val current = checkNotNull(gate.pending)
        gate.dismiss(old)
        gate.accept(old) { fail("stale authorization") }
        assertSame(current, gate.pending)
    }

    @Test fun unlockedSessionGoesStraightToTheEditor() {
        val gate = DeveloperAccess()
        var shown = false
        gate.request(true, "edit") { shown = true }
        assertTrue(shown)
        assertNull(gate.pending)
    }
}
