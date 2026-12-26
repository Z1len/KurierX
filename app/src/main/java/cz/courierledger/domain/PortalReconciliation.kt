package cz.courierledger.domain

import cz.courierledger.db.ShiftStatus
import cz.courierledger.portal.PortalIntervals
import cz.courierledger.portal.PortalRecord
import java.time.LocalDate
import java.time.ZoneId

internal data class PortalLine(
    val field: String, val from: LocalDate, val through: LocalDate, val capturedAt: Long,
    val local: Long, val portal: Long, val pending: Boolean
) {
    val delta: Long get() = portal - local
}

internal fun ReportSnapshot.reconcilePortal(
    records: List<PortalRecord>, range: ReportWindow, today: LocalDate, owner: String
): List<PortalLine> {
    if (owner.isBlank() || records.isEmpty()) return emptyList()
    val series = PortalIntervals()
    records.forEach { series.add(it.through, it.readings, it.moneyConfirmed) }
    val cache = mutableMapOf<ReportWindow, PeriodReport>()
    return series.select(range.from, range.to, today, ZoneId.systemDefault()).mapNotNull { interval ->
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
        val local = when (interval.field) {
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
