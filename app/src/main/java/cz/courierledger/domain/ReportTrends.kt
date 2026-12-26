package cz.courierledger.domain

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

internal enum class ReportScope { DAY, WEEK, MONTH, ALL, CUSTOM }
internal enum class ReportMetric { INCOME, ORDERS, TIPS, WORK }

internal data class ReportWindow(val from: LocalDate, val to: LocalDate) {
    init { require(!to.isBefore(from)) }
    val days: Long get() = ChronoUnit.DAYS.between(from, to) + 1

    fun previous(scope: ReportScope): ReportWindow? = when (scope) {
        ReportScope.DAY -> ReportWindow(from.minusDays(1), from.minusDays(1))
        ReportScope.WEEK -> ReportWindow(from.minusWeeks(1), to.minusWeeks(1))
        ReportScope.MONTH -> {
            val previous = YearMonth.from(from).minusMonths(1)
            val last = if (to.dayOfMonth == to.lengthOfMonth()) previous.lengthOfMonth()
                else minOf(to.dayOfMonth, previous.lengthOfMonth())
            ReportWindow(previous.atDay(1), previous.atDay(last))
        }
        ReportScope.CUSTOM -> ReportWindow(from.minusDays(days), from.minusDays(1))
        ReportScope.ALL -> null
    }
}

internal fun reportWindow(scope: ReportScope, anchor: LocalDate, today: LocalDate,
                          custom: ReportWindow, history: List<ShiftHistorySummary>): ReportWindow {
    return when (scope) {
        ReportScope.DAY -> ReportWindow(anchor, anchor)
        ReportScope.WEEK -> {
            val first = anchor.minusDays(anchor.dayOfWeek.value - 1L)
            val last = first.plusDays(6)
            ReportWindow(first, if (today in first..last) today else last)
        }
        ReportScope.MONTH -> {
            val month = YearMonth.from(anchor)
            ReportWindow(month.atDay(1), if (YearMonth.from(today) == month) today else month.atEndOfMonth())
        }
        ReportScope.ALL -> {
            val first = history.minOfOrNull { it.shift.date }?.let { LocalDate.parse(it) } ?: today
            val last = history.maxOfOrNull { it.shift.date }?.let { LocalDate.parse(it) } ?: today
            ReportWindow(first, last)
        }
        ReportScope.CUSTOM -> custom
    }
}

internal fun PeriodStatistics.metricValue(metric: ReportMetric): Long = when (metric) {
    ReportMetric.INCOME -> grossHellers
    ReportMetric.ORDERS -> factualOrders.toLong()
    ReportMetric.TIPS -> tipsHellers
    ReportMetric.WORK -> workedMillis / 60_000L
}

internal data class ReportLine(val dates: List<LocalDate>, val values: List<Long>)

// Use the same non-deleted shifts and amounts as the payout. Aggregate time in milliseconds
// before converting, or rounding every shift separately will lose minutes.
internal class ReportTrends(history: List<ShiftHistorySummary>, private val metric: ReportMetric) {
    private val byDay = history.groupBy { LocalDate.parse(it.shift.date) }.mapValues { (_, shifts) ->
        shifts.sumOf { shift -> when (metric) {
            ReportMetric.INCOME -> shift.grossHellers
            ReportMetric.ORDERS -> shift.factualOrders.toLong()
            ReportMetric.TIPS -> shift.tipsHellers
            ReportMetric.WORK -> shift.workedMillis
        } }
    }
    private val byMonth = byDay.entries.groupBy { YearMonth.from(it.key) }
    private fun units(amount: Long) = if (metric == ReportMetric.WORK) amount / 60_000L else amount

    fun line(period: ReportWindow, cumulative: Boolean, monthly: Boolean = false): ReportLine {
        val start = period.from
        val dates: List<LocalDate>
        val amounts: List<Long>
        if (monthly) {
            val first = YearMonth.from(start)
            val last = YearMonth.from(period.to)
            val count = ChronoUnit.MONTHS.between(first, last) + 1
            // A malformed or very distant imported year should not allocate an unbounded axis.
            val months = if (count > 1200) byMonth.keys.filter { it in first..last }.sorted()
                else List(count.toInt()) { first.plusMonths(it.toLong()) }
            dates = months.map { it.atDay(1) }
            amounts = months.map { month ->
                byMonth[month].orEmpty().sumOf { if (it.key in start..period.to) it.value else 0L }
            }
        } else {
            // Custom ranges longer than 62 days are shown by month.
            require(period.days <= 62)
            dates = List(period.days.toInt()) { start.plusDays(it.toLong()) }
            amounts = dates.map { byDay[it] ?: 0L }
        }
        var total = 0L
        return ReportLine(dates, amounts.map {
            total = if (cumulative) total + it else it
            units(total)
        })
    }

    // Keep distinct years and each month's real calendar length. No invented Feb 30/31.
    fun otherMonths(window: ReportWindow, today: LocalDate, fullMonths: Boolean): Map<YearMonth, ReportLine> {
        val focus = YearMonth.from(window.from)
        val current = YearMonth.from(today)
        val cutoff = if (fullMonths || window.to.dayOfMonth == focus.lengthOfMonth()) 31 else window.to.dayOfMonth
        return byMonth.keys.asSequence().filter { it != focus && it <= current }
            .sortedDescending().associateWith { month ->
                val end = minOf(month.lengthOfMonth(), cutoff, if (month == current) today.dayOfMonth else 31)
                line(ReportWindow(month.atDay(1), month.atDay(end)), cumulative = true)
            }
    }
}
