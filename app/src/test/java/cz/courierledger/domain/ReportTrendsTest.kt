package cz.courierledger.domain

import cz.courierledger.db.ShiftEntity
import cz.courierledger.db.ShiftStatus
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class ReportTrendsTest {
    private val today = LocalDate.parse("2026-01-08")
    private val custom = window("2025-12-29", "2026-01-02")
    private fun window(from: String, to: String) = ReportWindow(LocalDate.parse(from), LocalDate.parse(to))
    private fun shift(date: String, orders: Int, tips: Long = 0, millis: Long = 0) = ShiftHistorySummary(
        ShiftEntity(date = date, plannedRings = 1, startedAt = 0L, endedAt = millis, status = ShiftStatus.COMPLETE),
        emptyList(), 1, 1, orders, orders, tips, orders * 5_000L + tips
    )

    @Test fun currentMonthComparesOnlyElapsedDatesAcrossYears() {
        val period = reportWindow(ReportScope.MONTH, today.withDayOfMonth(1), today, custom, emptyList())
        assertEquals(window("2026-01-01", "2026-01-08"), period)
        val previous = period.previous(ReportScope.MONTH)!!
        assertEquals(window("2025-12-01", "2025-12-08"), previous)
        val data = listOf(shift("2025-12-08", 2), shift("2025-12-09", 8))
        assertEquals(2L, ReportTrends(data, ReportMetric.ORDERS).line(previous, true).values.last())
    }

    @Test fun completedMonthsUseActualLengthsAndPartialMarchStopsAtEndOfFebruary() {
        for (year in listOf(2024, 2025)) {
            val end = YearMonth.of(year, 2).atEndOfMonth()
            val february = reportWindow(ReportScope.MONTH, end, today, custom, emptyList())
            assertEquals(if (year == 2024) 29L else 28L, february.days)
            assertEquals(31L, february.previous(ReportScope.MONTH)!!.days)
            val march = ReportWindow(LocalDate.of(year, 3, 1), LocalDate.of(year, 3, 30))
            assertEquals(february, march.previous(ReportScope.MONTH))
        }
    }

    @Test fun dayWeekAndCustomAreInclusiveAndDoNotOverlapPreviousDates() {
        val day = reportWindow(ReportScope.DAY, today, today, custom, emptyList())
        assertEquals(window("2026-01-07", "2026-01-07"), day.previous(ReportScope.DAY))
        val week = reportWindow(ReportScope.WEEK, today, today, custom, emptyList())
        assertEquals(window("2026-01-05", "2026-01-08"), week)
        assertEquals(window("2025-12-29", "2026-01-01"), week.previous(ReportScope.WEEK))
        val lastWeek = reportWindow(ReportScope.WEEK, today.minusWeeks(1), today, custom, emptyList())
        assertEquals(window("2025-12-29", "2026-01-04"), lastWeek)
        assertEquals(custom, reportWindow(ReportScope.CUSTOM, today, today, custom, emptyList()))
        assertEquals(window("2025-12-24", "2025-12-28"), custom.previous(ReportScope.CUSTOM))
    }

    @Test fun dailyLinesSumMultipleShiftsAndKeepGapsAndFractionalMinutes() {
        val data = listOf(
            shift("2026-01-03", 7, 180, 59_000), shift("2026-01-01", 2, 20, 32_000),
            shift("2026-01-01", 3, 40, 35_000)
        )
        val range = window("2026-01-01", "2026-01-03")
        val totals = periodTotals(data, range.from, range.to)
        val daily = ReportTrends(data, ReportMetric.ORDERS).line(range, false)
        assertEquals(listOf(5L, 0L, 7L), daily.values)
        assertEquals(range.from.plusDays(1), daily.dates[1])
        assertEquals(listOf(1L, 0L, 0L), ReportTrends(data, ReportMetric.WORK).line(range, false).values)
        val expected = mapOf(
            ReportMetric.WORK to listOf(1L, 1L, 2L), ReportMetric.ORDERS to listOf(5L, 5L, 12L),
            ReportMetric.INCOME to listOf(25_060L, 25_060L, 60_240L), ReportMetric.TIPS to listOf(60L, 60L, 240L)
        )
        expected.forEach { (metric, values) ->
            val series = ReportTrends(data, metric).line(range, true)
            assertEquals(values, series.values)
            assertEquals(totals.metricValue(metric), series.values.last())
        }
    }

    @Test fun monthlySeriesKeepMissingMonthsAndRespectPartialBoundaries() {
        val data = listOf(shift("2025-10-01", 7), shift("2026-01-05", 2),
            shift("2025-10-31", 1), shift("2025-12-05", 4), shift("2026-01-06", 8))
        val all = reportWindow(ReportScope.ALL, today, today, custom, data)
        assertEquals(window("2025-10-01", "2026-01-06"), all)
        assertNull(all.previous(ReportScope.ALL))
        val range = window("2025-10-15", "2026-01-05")
        val trends = ReportTrends(data, ReportMetric.ORDERS)
        assertEquals(listOf(1L, 0L, 4L, 2L), trends.line(range, false, monthly = true).values)
        assertEquals(listOf(1L, 1L, 5L, 7L), trends.line(range, true, monthly = true).values)
    }

    @Test fun overlayKeepsSeparateYearsAndCanCompareFullMonthsOrOnlyElapsedDays() {
        val data = listOf(shift("2024-02-29", 9), shift("2025-02-28", 8), shift("2025-01-08", 5),
            shift("2025-01-09", 7), shift("2026-01-01", 3), shift("2026-02-01", 6))
        val trends = ReportTrends(data, ReportMetric.ORDERS)
        val period = window("2026-01-01", "2026-01-08")
        val partial = trends.otherMonths(period, today, fullMonths = false)
        assertEquals(listOf(YearMonth.of(2025, 2), YearMonth.of(2025, 1), YearMonth.of(2024, 2)), partial.keys.toList())
        assertTrue(partial.values.all { it.values.size == 8 })
        assertEquals(listOf(0L, 5L, 0L), partial.values.map { it.values.last() })
        val full = trends.otherMonths(period, today, fullMonths = true)
        assertEquals(listOf(28, 31, 29), full.values.map { it.values.size })
        assertEquals(listOf(8L, 12L, 9L), full.values.map { it.values.last() })
        val past = trends.otherMonths(window("2025-02-01", "2025-02-28"), today, fullMonths = true)
        assertEquals(today, past.getValue(YearMonth.from(today)).dates.last())
    }

    @Test fun emptyHistoryHasOneZeroAndNoOverlay() {
        val period = reportWindow(ReportScope.ALL, today, today, custom, emptyList())
        val trends = ReportTrends(emptyList(), ReportMetric.INCOME)
        assertEquals(ReportWindow(today, today), period)
        assertEquals(listOf(0L), trends.line(period, true, monthly = true).values)
        assertTrue(trends.otherMonths(period, today, fullMonths = true).isEmpty())
    }
}
