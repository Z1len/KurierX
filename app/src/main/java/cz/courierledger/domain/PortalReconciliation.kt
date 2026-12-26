package cz.courierledger.domain

import cz.courierledger.db.ShiftStatus
import cz.courierledger.portal.PortalFields
import cz.courierledger.portal.PortalIntervals
import cz.courierledger.portal.PortalRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class PortalLine(
    val field: String, val from: LocalDate, val through: LocalDate, val capturedAt: Long,
    val local: Long?, val portal: Long, val pending: Boolean
) {
    val delta: Long? get() = local?.let { portal - it }
    val discrepancy: Boolean get() = !pending && local != null && local != portal
}

// Each counter has its own opening date. A partial scan must never supply
// a missing monetary value or a date for a different counter.
private fun ReportSnapshot.openingDates(
    records: List<PortalRecord>, range: ReportWindow, today: LocalDate
): Map<String, LocalDate> {
    if (range.from.dayOfMonth != 1) return emptyMap()
    val end = minOf(range.to, today, range.from.withDayOfMonth(range.from.lengthOfMonth()))
    val dates = range.from.toString()..end.toString()
    val tracked = history.filter { it.factualOrders > 0 && it.shift.date in dates }
    val first = tracked.minOfOrNull { it.shift.date }
    val firstFinish = tracked.asSequence().filter { it.shift.date == first }
        .flatMap { it.routes.asSequence() }.filter { it.factualOrders > 0 }
        .minOfOrNull { it.route.finishedAt ?: Long.MIN_VALUE } ?: Long.MIN_VALUE
    val openings = mutableMapOf<String, LocalDate>()
    for (field in listOf("orders_month", "tips", "bonuses", "penalties", "earnings")) {
        val entry = firstEntryDate(field, dates)
        val day = records.asSequence().filter { record ->
            val date = record.through.toString()
            if (date !in dates || (entry != null && date >= entry)) return@filter false
            if (field != "orders_month" && !record.moneyConfirmed) return@filter false
            val reading = record.readings[field] ?: return@filter false
            (first == null || date < first || (date == first && minOf(reading.at, record.firstCaptureAt) < firstFinish)) &&
                !reading.changed && PortalFields.valueOf(field, reading.value) != null
        }.maxOfOrNull { it.through }
        if (day != null) openings[field] = day
    }
    return openings
}

internal fun ReportSnapshot.reconcilePortal(
    records: List<PortalRecord>, range: ReportWindow, today: LocalDate, owner: String,
    closedOnly: Boolean = false
): List<PortalLine> {
    if (owner.isBlank() || records.isEmpty()) return emptyList()
    val zone = ZoneId.systemDefault()
    val openings = openingDates(records, range, today)
    val series = PortalIntervals()
    records.forEach {
        // Home keeps earlier closed results visible. Never drop a provisional
        // opening reading and silently compare the next scan to month-start zero.
        if (!closedOnly || it.through < Instant.ofEpochMilli(it.capturedAt).atZone(zone).toLocalDate()) {
            series.add(it.through, it.readings, it.moneyConfirmed)
        } else {
            val opening = it.readings.filterKeys { key -> openings[key] == it.through }
            series.add(it.through, opening, it.moneyConfirmed)
        }
    }
    val cache = mutableMapOf<ReportWindow, PeriodReport>()
    return series.select(range.from, range.to, today, zone, openings).mapNotNull { interval ->
        val window = ReportWindow(interval.from, interval.through)
        val dates = window.from.toString()..window.to.toString()
        val shifts = history.filter { it.shift.date in dates }
        // Legacy local ledgers can contain multiple accounts. Never attribute a
        // different courier's routes to this portal or mutate the local ledger.
        if (shifts.any { shift -> shift.routes.any {
                val uid = it.route.accountUid
                !uid.isNullOrBlank() && uid != owner
            } }) return@mapNotNull null
        val report = cache.getOrPut(window) { period(window.from, window.to) }
        val local = if (interval.through == openings[interval.field] ||
            (report.statistics.factualOrders == 0 && firstEntryDate(interval.field, dates) == null)
        ) null else when (interval.field) {
            "orders_month", "orders_total" -> report.statistics.factualOrders.toLong()
            "tips" -> report.statistics.tipsHellers
            "bonuses" -> report.money.bonuses.hellers + report.money.compensations.hellers
            "penalties" -> report.money.penalties.hellers
            "earnings" -> report.money.accrued.hellers
            else -> return@mapNotNull null
        }
        val open = shifts.any { it.shift.status == ShiftStatus.ACTIVE }
        PortalLine(interval.field, window.from, window.to, interval.at, local, interval.value,
            interval.provisional || open)
    }
}
