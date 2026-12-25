package cz.courierledger.domain

import cz.courierledger.db.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReportSnapshotTest {
    private val date = LocalDate.of(2026, 8, 28)
    private val shift = ShiftEntity(11, date.toString(), 3, 10L, 3_600_010L, ShiftStatus.COMPLETE)
    private val region = RouteEntity(1, shift.id, shift.date, RouteType.REGION, Warehouse.LIBOC, finishedAt = 500)
    private val express = RouteEntity(2, shift.id, shift.date, RouteType.EXPRESS, Warehouse.LIBOC, finishedAt = 900)
    private val history = buildHistory(
        listOf(shift),
        listOf(RouteTotals(region, 3, 2, 1, 1500), RouteTotals(express, 1, 1, 0, 400)),
        listOf(RateRuleEntity(5, shift.date, shift.date, 5500, 7500, 2),
               RateRuleEntity(3, shift.date, shift.date, 1000, 3000, 1))
    )
    private val snapshot = ReportSnapshot(history, listOf(
        StatisticsSnapshotEntity(2, 700L, 102, 3000, ""),
        StatisticsSnapshotEntity(1, 200L, 100, 1500, "")
    ), listOf(RouteTip(1, "Demo", "A", 1100), RouteTip(2, "Demo", "B", 400)),
        listOf(
            FinancialEntryEntity(1, FinancialType.BONUS, 2500, shift.date, "", DataSource.MANUAL),
            FinancialEntryEntity(2, FinancialType.PENALTY, -300, shift.date, "", DataSource.MANUAL),
            FinancialEntryEntity(3, FinancialType.COMPENSATION, 100, shift.date, "", DataSource.MANUAL),
            FinancialEntryEntity(4, FinancialType.BONUS, 900, "2026-07-01", "", DataSource.MANUAL)
        ), listOf(AdvanceEntity(1, 1000, shift.date)), listOf(FuelExpenseEntity("2026-08", 3100))
    )

    @Test fun historicalMergesAndRatesMatchShiftTotals() {
        val report = snapshot.period(date, date)
        assertEquals(4, report.statistics.clients)
        assertEquals(3, report.statistics.factualOrders)
        assertEquals(3, report.statistics.rings)
        assertEquals(3_600_000L, report.statistics.workedMillis)
        assertEquals(22500L, report.statistics.baseHellers)
        assertEquals(25000L, report.statistics.regionBonusHellers)
        assertEquals(1900L, report.statistics.tipsHellers)
        assertEquals(49400L, report.statistics.grossHellers)
        assertEquals(50600L, report.money.expectedPayout.hellers)
        assertEquals(100L, report.money.diesel.hellers)
        assertEquals(3100L, snapshot.period(date.withDayOfMonth(1), date.withDayOfMonth(31)).money.diesel.hellers)
    }

    @Test fun snapshotsCompareOnlyRingsFinishedBetweenCapturedTimes() {
        val comparison = snapshot.comparison
        assertEquals(true, comparison.matches)
        assertEquals(true, comparison.tipsMatch)
        assertEquals(2, comparison.routeOrdersBetween)
        assertEquals(1500L, comparison.routeTipsBetweenHellers)
    }

    @Test fun filteringNeverReusesValuesForAnotherRange() {
        val analytics = snapshot.period(null, null).analytics
        assertEquals("Demo A", analytics.topTipCustomerName)
        assertEquals(1100L, analytics.topTipCustomerHellers)
        assertEquals(1900L, analytics.topTipDayHellers)
        assertEquals("2026-08", analytics.topTipMonth)
        val empty = snapshot.period(date.plusDays(1), date.plusDays(1))
        assertEquals(0, empty.statistics.shifts)
        assertEquals(0L, empty.money.routeGross.hellers)
        assertNull(empty.analytics.topTipCustomerName)
    }

    @Test fun restoredDateWithoutRoutesStillCountsAsShift() {
        val single = buildHistory(listOf(shift), emptyList(), emptyList()).single()
        assertEquals(0L, single.grossHellers)
        assertEquals(0, single.factualOrders)
        assertEquals(0, single.completedRings)
    }
}
