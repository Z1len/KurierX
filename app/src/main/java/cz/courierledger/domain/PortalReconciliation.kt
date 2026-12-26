package cz.courierledger.domain

import cz.courierledger.db.ShiftStatus
import cz.courierledger.portal.PortalIntervals
import cz.courierledger.portal.PortalRecord
import java.time.LocalDate
import java.time.ZoneId

internal data class PortalLine(
    val field: String, val from: LocalDate, val through: LocalDate, val capturedAt: Long,
    val local: Long?, val portal: Long, val pending: Boolean, val opening: Boolean
) {
    val delta: Long? get() = local?.let { portal - it }
    val discrepancy: Boolean get() = !pending && local != null && local != portal
}

internal fun ReportSnapshot.reconcilePortal(
    records: List<PortalRecord>, range: ReportWindow, today: LocalDate, owner: String,
    closedOnly: Boolean = false
): List<PortalLine> {
    if (owner.isBlank() || records.isEmpty()) return emptyList()
    val series = PortalIntervals()
    records.forEach { series.add(it.through, it.readings, it.moneyConfirmed) }
    val intervals = series.select(range.from, range.to, today, ZoneId.systemDefault(), closedOnly)
    // Adjustments belong to calendar days. Include each closed day once even
    // if the courier completed more than one shift that day.
    val dailyMoney = mutableMapOf<String, PeriodMoneyResult>()
    return intervals.mapNotNull { interval ->
        val dates = interval.from.toString()..interval.through.toString()
        val shifts = history.filter { it.shift.deletedAt == null && it.shift.date in dates }
        // Never attribute another courier's routes in a legacy ledger to this account.
        if (shifts.any { shift -> shift.routes.any {
                val uid = it.route.accountUid
                !uid.isNullOrBlank() && uid != owner
            } }) return@mapNotNull null
        val closed = shifts.filter {
            it.shift.status == ShiftStatus.COMPLETE || it.shift.status == ShiftStatus.PARTIAL
        }
        val byDate = closed.groupBy { it.shift.date }
        val orders = closed.sumOf { it.factualOrders.toLong() }
        val local = when {
            interval.opening || closed.isEmpty() -> null
            orders == 0L && byDate.keys.none { firstEntryDate(interval.field, it..it) != null } -> null
            interval.field.startsWith("orders_") -> orders
            interval.field == "tips" -> closed.sumOf { it.tipsHellers }
            else -> byDate.entries.sumOf { (day, completed) ->
                val money = dailyMoney.getOrPut(day) {
                    val date = LocalDate.parse(day)
                    // period() includes active shifts, so replace its gross with the closed gross.
                    period(date, date).money.copy(routeGross = Money(completed.sumOf { it.grossHellers }))
                }
                when (interval.field) {
                    "bonuses" -> money.bonuses.hellers + money.compensations.hellers
                    "penalties" -> money.penalties.hellers
                    "earnings" -> money.accrued.hellers
                    else -> return@mapNotNull null
                }
            }
        }
        val open = shifts.any { it.shift.status == ShiftStatus.ACTIVE }
        PortalLine(interval.field, interval.from, interval.through, interval.at, local, interval.value,
            interval.provisional || open, interval.opening)
    }
}
