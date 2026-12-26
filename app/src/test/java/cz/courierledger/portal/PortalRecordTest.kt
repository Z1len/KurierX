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

    @Test fun firstDayRescansAndNewMonthlySeriesOfferOpeningAction() {
        val counters = setOf("orders_month", "orders_total")
        val archive = PortalArchive().append(PortalRecord(december, mapOf(
            "orders_month" to row("110", 1), "orders_total" to row("910", 1),
            "tips" to row("120 Kč", 1)), false))
        assertTrue(archive.startsTracking(december, counters, false))
        assertTrue(archive.startsTracking(january, counters, false))
        assertFalse(archive.startsTracking(january, setOf("orders_total"), false))
        assertFalse(archive.startsTracking(january, setOf("rating", "karma"), false))
        assertTrue(archive.startsTracking(january, setOf("tips"), true))
        assertFalse(archive.append(orders(january, "10", 2)).startsTracking(january.plusDays(1), counters, false))
    }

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

    @Test fun alternatingPartialScansKeepOnlyLatestIdenticalCaptures() {
        val saved = PortalArchive()
            .append(orders(december, "214", 1))
            .append(PortalRecord(december, mapOf("tips" to row("1325 CZK", 2)), true))
            .append(orders(december, "214", 3))
            .append(PortalRecord(december, mapOf("tips" to row("1325 Kč", 4)), true))
        assertEquals(listOf(4L, 3L), saved.records.map { it.capturedAt })
        assertEquals(listOf(setOf("tips"), setOf("orders_month")), saved.records.map { it.readings.keys })
        assertEquals(listOf(true, false), saved.records.map { it.moneyConfirmed })
        assertEquals(3L, saved.display.getValue("orders_month").at)
        assertEquals(4L, saved.display.getValue("tips").at)
        assertSame(saved, saved.append(orders(december, "214", 1)))
    }

    @Test fun overlappingPartialCorrectionPreservesEarlierValueAndItsReturn() {
        val saved = PortalArchive()
            .append(orders(december, "214", 1))
            .append(PortalRecord(december, mapOf(
                "orders_month" to row("215", 2), "orders_total" to row("1281", 2)), false))
            .append(orders(december, "214", 3))
        assertEquals(listOf("214", "215", "214"),
            saved.records.map { it.readings.getValue("orders_month").value })
        assertEquals(listOf(1, 2, 1), saved.records.map { it.readings.size })
    }

    @Test fun confirmationChangesAndDistinctReportDatesStaySeparate() {
        fun tips(day: LocalDate, at: Long, confirmed: Boolean) =
            PortalRecord(day, mapOf("tips" to row("1325 Kč", at)), confirmed)
        val saved = PortalArchive()
            .append(tips(december, 1, false))
            .append(tips(december, 2, true))
            .append(tips(december, 3, false))
            .append(tips(january, 4, false))
        assertEquals(listOf(4L, 3L, 2L, 1L), saved.records.map { it.capturedAt })
        assertEquals(listOf(false, false, true, false), saved.records.map { it.moneyConfirmed })
    }

    @Test fun mixedTimestampRescanCannotDiscardFresherEvidenceForOneField() {
        fun scan(monthAt: Long, totalAt: Long) = PortalRecord(december, mapOf(
            "orders_month" to row("214", monthAt), "orders_total" to row("1280", totalAt)), false)
        val saved = PortalArchive().append(scan(3, 4)).append(scan(2, 5))
        assertEquals(listOf(5L, 4L), saved.records.map { it.capturedAt })
        assertEquals(3L, saved.display.getValue("orders_month").at)
        assertEquals(5L, saved.display.getValue("orders_total").at)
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
