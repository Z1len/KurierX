package cz.courierledger.portal

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PortalRecordTest {
    private val december = LocalDate.of(2026, 12, 31)
    private val january = december.plusDays(1)

    private fun row(value: String, at: Long) = PortalReview.Reading(value, at, false)
    private fun orders(through: LocalDate, value: String, at: Long) =
        PortalRecord(through, mapOf("orders_month" to row(value, at)), false)

    @Test fun undatedSummaryIsDisplayOnly() {
        val old = PortalArchive(display = mapOf("orders_month" to row("201", 1)))
        val after = old.append(PortalRecord(january, mapOf("tips" to row("10.50 CZK", 2)), true))
        assertEquals("201", after.display["orders_month"]?.value)
        assertEquals("10,5 Kč", after.display["tips"]?.value)
        assertEquals(setOf("tips"), after.records.single().readings.keys)
        assertEquals(2L, after.records.single().capturedAt)
    }

    @Test fun partialCapturesNeverInheritDatesOrConfirmation() {
        val saved = PortalArchive()
            .append(orders(december, "420", 1))
            .append(PortalRecord(december, mapOf("tips" to row("300 Kč", 2)), false))
            .append(PortalRecord(december, mapOf("bonuses" to row("20 Kč", 3)), true))
            .append(orders(january, "0", 4))
        assertEquals(listOf(january, december, december, december), saved.records.map { it.through })
        assertEquals(listOf("orders_month", "bonuses", "tips", "orders_month"),
            saved.records.map { it.readings.keys.single() })
        assertEquals(listOf(false, true, false, false), saved.records.map { it.moneyConfirmed })
        assertEquals("0", saved.display["orders_month"]?.value)
        assertEquals("300 Kč", saved.display["tips"]?.value)
    }

    @Test fun deduplicatesRescansButKeepsCorrectionsAndDifferentReportingDates() {
        val original = orders(december, "10", 11)
        val first = PortalArchive().append(original)
        assertSame(first, first.append(orders(december, "10", 11)))
        val again = first.append(orders(december, "10", 12))
        assertEquals(12L, again.records.single().capturedAt)
        val corrected = again.append(orders(december, "11", 13))
        assertSame(corrected, corrected.append(orders(december, "10", 12)))
        assertEquals("11", corrected.display["orders_month"]?.value)
        val next = corrected.append(orders(january, "11", 14))
        assertEquals(listOf(14L, 13L, 12L), next.records.map { it.capturedAt })
    }

    @Test fun delayInSavingDoesNotMoveOlderCaptureToFront() {
        val saved = PortalArchive().append(orders(january, "30", 5))
            .append(orders(december, "412", 2))
        assertEquals(listOf(5L, 2L), saved.records.map { it.capturedAt })
        assertEquals("30", saved.display["orders_month"]?.value)
    }

    @Test fun cannotSaveUnknownFieldsOrRawText() {
        val history = PortalArchive()
        for (invalid in listOf(
            orders(december, "order #14", 1),
            PortalRecord(december, mapOf("note" to row("17", 1)), false),
            PortalRecord(december, emptyMap(), false)
        )) {
            assertThrows(IllegalArgumentException::class.java) { history.append(invalid) }
        }
        assertTrue(history.records.isEmpty())
    }

    @Test fun boundedNewestFirstHistoryPreservesLastSeenDisplayValues() {
        val old = PortalRecord(december, mapOf("rating" to row("4.85", 1)), false)
        val full = PortalArchive(mapOf("rating" to row("4,85", 1)),
            List(PortalArchive.LIMIT - 1) { orders(december, "10", (PortalArchive.LIMIT - it).toLong()) } + old)
        val newer = full.append(orders(january, "3", PortalArchive.LIMIT + 1L))
        assertEquals(PortalArchive.LIMIT, newer.records.size)
        assertEquals(january, newer.records.first().through)
        assertEquals(2L, newer.records.last().capturedAt)
        assertEquals("4,85", newer.display["rating"]?.value)
    }
}
