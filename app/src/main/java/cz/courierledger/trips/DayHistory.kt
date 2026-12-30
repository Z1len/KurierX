package cz.courierledger.trips

import cz.courierledger.db.RouteType
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal fun Stop.completionMinute(): Int? {
    if (!window.startsWith("Doručeno ")) return null
    return runCatching { LocalTime.parse(window.removePrefix("Doručeno ")).toSecondOfDay()/60 }.getOrNull()
}

internal fun dayMatches(old: Stop, card: Card): Boolean {
    val minute = card.completedMinute?.takeIf { it in 0..1439 }
    // Different confirmed completion times can represent different runs in a
    // whole-day import. Capture fingerprints must not erase a later real run.
    return RouteCheck.addressSeen(listOf(old),card) &&
        (old.completionMinute()==null || minute==null || old.completionMinute()==minute) &&
        (sameScan(old,card.stop().copy(tip=card.tip)) ||
            old.personKey.isEmpty() || card.personKey.isEmpty() || old.personKey==card.personKey)
}

/** Re-reading an overlap may add evidence, never a second paid copy.
 * A second completion time or a second identifiable person permits another order.
 * Conflicting amounts require a decision, not a vote for whichever cropped frame was last.
 */
internal fun collectDay(existing: List<Stop>, cards: List<Card>, names: RouteCheck.NameEvidence? = null): List<Stop> {
    val rows = existing.toMutableList()
    for (card in cards) {
        val tip=card.tip ?: continue
        if (tip !in 0L..99_999_999L || card.key.isBlank() || card.bags !in -1..999) continue
        val minute = card.completedMinute?.takeIf{it in 0..1439}
        val stamp=minute?.let { "Doručeno " + LocalTime.of(it/60,it%60).format(DateTimeFormatter.ofPattern("HH:mm")) }.orEmpty()
        val fresh=card.stop().copy(tip=tip,window=stamp)
        val matches=rows.indices.filter { i ->
            dayMatches(rows[i],card)
        }
        when {
            matches.isEmpty() && rows.size<999 -> rows.add(fresh)
            matches.size==1 -> {
                val i=matches.single()
                val old=rows[i]
                if (old.addressEdited || old.cancelled || old.cargo.isNotEmpty()) continue
                val takeName = old.fullName.isBlank() || sameScan(old,fresh) &&
                    old.completionMinute() == minute && names?.canRestoreName(old, fresh, minute) == true
                rows[i]=old.copy(
                    tip=old.tip?.takeIf { it==tip },
                    bags=if (old.bags<0) fresh.bags else old.bags,
                    window=old.window.ifBlank{stamp},
                    firstName=if (takeName) fresh.firstName else old.firstName,
                    lastName=if (takeName) fresh.lastName else old.lastName,
                    floor=old.floor.ifBlank{fresh.floor}
                )
            }
        }
    }
    return rows
}

internal data class DayRun(val type: RouteType,val count: Int)
internal fun dailyGroups(stops: List<Stop>, runs: List<DayRun>): List<Pair<RouteType,List<Stop>>> {
    RouteCheck.validate(stops,stops.size,true)
    val delivered=RouteCheck.delivered(stops).sortedBy { it.completionMinute() ?: 1440 }
    require(runs.isNotEmpty() && runs.all { it.count in 1..999 } && runs.sumOf { it.count }==delivered.size) {
        "Количество заказов по трассам не совпадает с историей."
    }
    var cursor=0
    return runs.map { run ->
        val group=delivered.subList(cursor,cursor+run.count)
        cursor+=run.count
        run.type to group
    }
}
