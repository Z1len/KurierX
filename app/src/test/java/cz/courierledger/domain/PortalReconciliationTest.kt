package cz.courierledger.domain

import cz.courierledger.db.*
import cz.courierledger.portal.PortalArchive
import cz.courierledger.portal.PortalRecord
import cz.courierledger.portal.PortalReview
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class PortalReconciliationTest {
    private val owner = "courier-a"
    private val today = LocalDate.of(2026, 1, 9)
    private val month = ReportWindow(today.withDayOfMonth(1), today)
    private val first = today.withDayOfMonth(5)
    private val second = first.plusDays(1)

    private fun at(day: LocalDate, hour: Int) =
        day.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun shift(day: LocalDate, orders: Int, tips: Long, account: String = owner): ShiftHistorySummary {
        val row = ShiftEntity(day.toEpochDay(), day.toString(), 1, at(day, 9), at(day, 16), ShiftStatus.COMPLETE)
        val route = RouteEntity(row.id, row.id, row.date, RouteType.OT, Warehouse.LIBOC,
            finishedAt = at(day, 15), confirmed = true, accountUid = account)
        // One merged delivery per route. Client count and paid order count differ.
        return buildHistory(listOf(row), listOf(RouteTotals(route, orders + 1, orders, 1, tips)), emptyList()).single()
    }

    private fun snapshot(secondOwner: String = owner) = ReportSnapshot(
        listOf(shift(today, 4, 500), shift(second, 3, 250, secondOwner), shift(first, 2, 1050)),
        emptyList(), emptyList(),
        listOf(
            FinancialEntryEntity(1, FinancialType.BONUS, 1250, first.toString(), "", DataSource.MANUAL),
            FinancialEntryEntity(2, FinancialType.COMPENSATION, 250, second.toString(), "", DataSource.MANUAL),
            FinancialEntryEntity(3, FinancialType.PENALTY, -350, second.toString(), "", DataSource.MANUAL),
            FinancialEntryEntity(4, FinancialType.BONUS, 900, today.toString(), "", DataSource.MANUAL)
        ),
        listOf(AdvanceEntity(1, 1500, first.toString())), listOf(FuelExpenseEntity("2026-01", 3100))
    )

    private fun reading(
        day: LocalDate, vararg fields: Pair<String, String>, money: Boolean = false,
        captured: Long = at(day, 18)
    ) = PortalRecord(day, fields.associate { (key, value) ->
        key to PortalReview.Reading(value, captured, false)
    }, money)

    private fun compare(vararg records: PortalRecord, range: ReportWindow = month) =
        snapshot().reconcilePortal(records.toList(), range, today, owner)

    private fun ledger(vararg shifts: ShiftHistorySummary) = ReportSnapshot(
        shifts.toList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()
    )

    @Test fun firstImportWithoutLocalOrdersIsNeitherMismatchNorMatch() {
        val opening = reading(first, "orders_month" to "314", "orders_total" to "5402",
            "rating" to "4,86", captured = at(second, 12))
        for (closed in listOf(false, true)) {
            val line = ledger().reconcilePortal(listOf(opening), month, today, owner, closed).single()
            assertEquals(314L, line.portal)
            assertTrue(line.opening)
            assertNull(line.local)
            assertNull(line.delta)
            assertFalse(line.discrepancy)
        }
    }

    @Test fun subsequentImportComparesOnlyGrowthAgainstTrackedDays() {
        val data = ledger(shift(second, 16, 0), shift(today, 5, 0))
        val initial = reading(first, "orders_month" to "313")
        val corrected = reading(first, "orders_month" to "314", captured = at(second, 12))
        for (finalCount in listOf(330L, 332L)) {
            val latest = reading(second, "orders_month" to finalCount.toString(), captured = at(today, 10))
            val line = data.reconcilePortal(listOf(latest, corrected, initial), month, today, owner).single()
            assertEquals(second, line.from)
            assertEquals(second, line.through)
            assertEquals(16L, line.local)
            assertEquals(finalCount - 314L, line.portal)
            assertEquals(finalCount - 330L, line.delta)
            assertEquals(finalCount != 330L, line.discrepancy)
        }
    }

    @Test fun provisionalOpeningDoesNotBecomeAHomeAlertAfterFirstRoute() {
        val opening = reading(first, "orders_month" to "314", captured = at(first, 9))
        val latest = reading(second, "orders_month" to "332", captured = at(today, 10))
        val data = ledger(shift(first, 5, 0), shift(second, 16, 0))
        assertNull(data.reconcilePortal(listOf(opening), month, today, owner).single().delta)
        for (closed in listOf(false, true)) {
            val line = data.reconcilePortal(listOf(opening, latest), month, today, owner, closed).single()
            assertEquals(18L, line.portal)
            assertEquals(16L, line.local)
            assertTrue(line.pending)
            assertFalse(line.discrepancy)
        }
    }

    @Test fun rescanAfterWorkKeepsTheOriginalPreShiftOpeningTime() {
        val records = PortalArchive()
            .append(reading(first, "orders_month" to "124", captured = at(first, 9)))
            .append(reading(first, "orders_month" to "124", captured = at(first, 18))).records
        assertEquals(at(first, 18), records.single().capturedAt)
        assertEquals(at(first, 9), records.single().firstCaptureAt)
        val data = ledger(shift(first, 12, 0))
        assertNull(data.reconcilePortal(records, month, today, owner).single().delta)
    }

    @Test fun repeatedImportsWithoutLocalOrdersNeverBecomeAMismatch() {
        val records = listOf(reading(first, "orders_month" to "314", captured = at(second, 12)),
            reading(second, "orders_month" to "330", captured = at(today, 10)))
        val line = ledger().reconcilePortal(records, month, today, owner).single()
        assertEquals(16L, line.portal)
        assertFalse(line.opening)
        assertNull(line.delta)
        assertFalse(line.discrepancy)
    }

    @Test fun confirmedTipsAndOrdersDoNotCreateInitialDebtOrDuplicatePayroll() {
        val start = reading(first, "tips" to "3400 Kč", "orders_month" to "214", money = true,
            captured = at(second, 12))
        val end = reading(second, "tips" to "3450 Kč", "orders_month" to "221", money = true,
            captured = at(today, 12))
        val initial = ledger().reconcilePortal(listOf(start), month, today, owner)
        assertEquals(2, initial.size)
        assertTrue(initial.all { it.delta == null && !it.discrepancy })
        val snapshot = ledger(shift(second, 7, 5000))
        val result = snapshot.reconcilePortal(listOf(start, end), month, today, owner)
        assertEquals(setOf(7L, 5000L), result.map { it.portal }.toSet())
        assertTrue(result.all { it.delta == 0L && it.from == second })
        assertEquals(5000L, snapshot.period(month.from, today).statistics.tipsHellers)
    }

    @Test fun firstImportWithOlderClosedShiftsAndPaymentsIsOnlyAnOpening() {
        val record = reading(second, "orders_month" to "320", "bonuses" to "80 Kč",
            "tips" to "123 Kč", "penalties" to "-20 Kč", "earnings" to "2000 Kč",
            money = true, captured = at(today, 10))
        for (closed in listOf(false, true)) {
            val lines = snapshot().reconcilePortal(listOf(record), month, today, owner, closed)
            assertEquals(5, lines.size)
            assertTrue(lines.all { it.opening && it.local == null && it.delta == null && !it.discrepancy })
            assertTrue(lines.all { it.through == second && it.capturedAt == at(today, 10) })
        }
    }

    @Test fun thirdReadingOnlyComparesGrowthSinceTheSecondReading() {
        val records = listOf(
            reading(first.minusDays(1), "orders_month" to "100", captured = at(first, 9)),
            reading(first, "orders_month" to "150", captured = at(second, 9)),
            reading(second, "orders_month" to "153", captured = at(today, 9))
        )
        val line = snapshot().reconcilePortal(records, month, today, owner).single()
        assertFalse(line.opening)
        assertEquals(second, line.from)
        assertEquals(second, line.through)
        assertEquals(3L, line.portal)
        assertEquals(3L, line.local)
        assertEquals(0L, line.delta)
    }

    @Test fun plannedActiveDeletedAndUnrelatedShiftsAreNotLocalEvidence() {
        val opening = reading(first, "orders_month" to "225", captured = at(second, 10))
        val end = reading(second, "orders_month" to "228", captured = at(today, 10))
        val candidate = shift(second, 3, 250)
        for (row in listOf(
            candidate.shift.copy(status = ShiftStatus.PLANNED, endedAt = null),
            candidate.shift.copy(status = ShiftStatus.ACTIVE, endedAt = null),
            candidate.shift.copy(deletedAt = at(today, 9))
        )) {
            val data = ledger(shift(first, 15, 0), candidate.copy(shift = row), shift(today, 15, 0))
            val line = data.reconcilePortal(listOf(opening, end), month, today, owner).single()
            assertFalse(line.opening)
            assertNull(line.local)
            assertNull(line.delta)
            assertFalse(line.discrepancy)
        }
    }

    @Test fun onlyClosedRoutesContributeWhenAnotherShiftIsStillActive() {
        val completed = shift(second, 3, 250)
        val active = shift(second, 5, 550)
        val data = ledger(
            completed.copy(shift = completed.shift.copy(status = ShiftStatus.PARTIAL)),
            active.copy(shift = active.shift.copy(id = 100, status = ShiftStatus.ACTIVE, endedAt = null))
        )
        val opening = reading(first, "orders_month" to "225", "tips" to "20 Kč",
            "earnings" to "1000 Kč", money = true, captured = at(second, 10))
        val end = reading(second, "orders_month" to "228", "tips" to "22,5 Kč",
            "earnings" to "1152,5 Kč", money = true, captured = at(today, 10))
        val lines = data.reconcilePortal(listOf(opening, end), month, today, owner)
        assertEquals(setOf(3L, 250L, 15250L), lines.map { it.local }.toSet())
        assertTrue(lines.all { it.pending && it.delta == 0L && !it.discrepancy })
    }

    @Test fun adjustmentsRequireAClosedShiftOnTheSameDayAndAreCountedOnce() {
        val data = ReportSnapshot(
            listOf(shift(second, 1, 0), shift(second, 2, 0)), emptyList(), emptyList(),
            listOf(
                FinancialEntryEntity(1, FinancialType.BONUS, 750, first.toString(), "", DataSource.MANUAL),
                FinancialEntryEntity(2, FinancialType.BONUS, 250, second.toString(), "", DataSource.MANUAL)
            ), emptyList(), emptyList()
        )
        val opening = reading(first.minusDays(1), "bonuses" to "40 Kč", money = true, captured = at(first, 9))
        val end = reading(second, "bonuses" to "42,5 Kč", money = true, captured = at(today, 9))
        val line = data.reconcilePortal(listOf(opening, end), month, today, owner).single()
        assertEquals(250L, line.local)
        assertEquals(0L, line.delta)
    }

    @Test fun correctionsAndPartialReadsAreResolvedPerFieldWithoutAddingSnapshots() {
        val fixed = reading(second, "orders_month" to "5", captured = at(second, 19))
        val lines = compare(reading(second, "tips" to "13 Kč", money = true, captured = at(second, 20)),
            fixed, fixed, reading(second, "orders_month" to "3"))
        assertEquals(2, lines.size)
        assertEquals(setOf(5L, 1300L), lines.map { it.portal }.toSet())
        assertTrue(lines.all { it.opening && it.delta == null && !it.discrepancy })
    }

    @Test fun uncertainMoneyAndMissingFieldsNeverBecomeZero() {
        val opening = reading(first.minusDays(1), "orders_month" to "0", captured = at(first, 14))
        val line = compare(opening, reading(second, "orders_month" to "4", "tips" to "100 Kč",
            "earnings" to "50 Kč", "bonuses" to "7 Kč", "penalties" to "2 Kč", captured = at(second.plusDays(1), 12))).single()
        assertEquals(5L, line.local)
        assertEquals(-1L, line.delta)
        assertFalse(line.pending)
    }

    @Test fun sameDayDiscrepancyWaitsForPortalUpdate() {
        val opening = reading(first.minusDays(1), "orders_month" to "0", captured = at(first, 14))
        val line = compare(opening, reading(today, "orders_month" to "7")).single()
        assertEquals(9L, line.local)
        assertEquals(-2L, line.delta)
        assertTrue(line.pending)
    }

    @Test fun confirmedAmountsUseHellersAndAccrualBeforeFuelAndAdvances() {
        val data = snapshot()
        val before = data.period(month.from, second).money
        val opening = reading(first.minusDays(1), "tips" to "10 Kč", "bonuses" to "5 Kč",
            "penalties" to "-1 Kč", "earnings" to "300 Kč", money = true, captured = at(first, 14))
        val record = reading(second, "tips" to "23 Kč", "bonuses" to "20 Kč",
            "penalties" to "-4,5 Kč", "earnings" to "574,51 Kč", money = true, captured = at(today, 14))
        val lines = data.reconcilePortal(listOf(opening, record), month, today, owner).associateBy { it.field }
        assertEquals(1300L, lines.getValue("tips").local)
        assertEquals(1500L, lines.getValue("bonuses").local)
        assertEquals(350L, lines.getValue("penalties").portal)
        for (field in listOf("tips", "bonuses", "penalties")) assertEquals(0L, lines.getValue(field).delta)
        assertEquals(27450L, lines.getValue("earnings").local)
        assertEquals(1L, lines.getValue("earnings").delta)
        assertEquals(before, data.period(month.from, second).money)
    }

    @Test fun subrangeRequiresAnExactOpeningReading() {
        val day = ReportWindow(second, second)
        val end = reading(second, "orders_month" to "5", "tips" to "13 Kč", money = true)
        assertTrue(compare(end, range = day).isEmpty())
        val earlier = reading(first.minusDays(1), "orders_month" to "1")
        assertTrue(compare(end, earlier, range = day).isEmpty())
        val start = reading(first, "orders_month" to "2", "tips" to "10,5 Kč", money = true)
        val lines = compare(end, start, range = day)
        assertEquals(setOf(3L, 250L), lines.map { it.portal }.toSet())
        assertTrue(lines.all { it.from == second && it.through == second && it.delta == 0L })
    }

    @Test fun lifetimeCounterComparesOnlyGrowthAndRejectsResets() {
        val day = ReportWindow(second, second)
        val end = reading(second, "orders_total" to "1003")
        assertTrue(compare(end, range = day).isEmpty())
        val line = compare(end, reading(first, "orders_total" to "1000"), range = day).single()
        assertEquals(3L, line.portal)
        assertEquals(3L, line.local)
        assertTrue(compare(end, reading(first, "orders_total" to "1005"), range = day).isEmpty())
    }

    @Test fun lastMonthsCountersDoNotLeakIntoNewYear() {
        val december = reading(month.from.minusDays(1), "orders_month" to "310", "tips" to "155 Kč", money = true)
        assertTrue(compare(december).isEmpty())
        val line = compare(reading(first, "orders_month" to "2"), december).single()
        assertEquals(2L, line.portal)
        assertTrue(line.opening)
        assertNull(line.delta)
        assertFalse(line.discrepancy)
    }

    @Test fun foreignAccountRoutePreventsCrossAccountComparison() {
        val records = listOf(
            reading(first, "orders_month" to "2", "tips" to "10,5 Kč", money = true),
            reading(second, "orders_month" to "5", "tips" to "13 Kč", money = true)
        )
        assertTrue(snapshot("courier-b").reconcilePortal(records, month, today, owner).isEmpty())
    }
}
