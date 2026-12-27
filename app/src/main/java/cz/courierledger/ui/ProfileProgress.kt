package cz.courierledger.ui

import android.content.Context
import cz.courierledger.addresses.AddressHints
import cz.courierledger.addresses.AddressStore
import cz.courierledger.addresses.Flag
import cz.courierledger.db.OrderEntity
import cz.courierledger.db.RouteTotals
import cz.courierledger.db.RouteType
import cz.courierledger.db.ShiftEntity
import cz.courierledger.db.ShiftStatus
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.KurierXFeatureStore
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun profileRankIndex(total: Int) = profileRanks.indexOfLast { (n, _) -> n <= total }
internal fun profileForm(monthly: Int) = (monthly / 50).coerceIn(1, profileForms.size)

internal data class ProfileProgress(
    val total: Int,
    val monthly: Int,
    val values: Map<ProfileMetric, Int>,
    val unlocks: Map<Int, String>
) {
    val rank: Int get() = profileRankIndex(total)
    val noLift: Int get() = values[ProfileMetric.STAIRS] ?: 0
    val form: Int get() = profileForm(monthly)
}

internal fun profilePrefs(context: Context, uid: String?) = context.getSharedPreferences(
    "kx_wardrobe_v1_" + AddressHints.account(uid), Context.MODE_PRIVATE
)

internal fun profileUnlocked(context: Context, uid: String?): Map<Int, String> {
    val prefs = profilePrefs(context, uid)
    return profileAwards.mapNotNull { item ->
        prefs.getString("award_" + item.id, null)?.let { item.id to it }
    }.toMap()
}

internal fun changeOutfit(current: Set<Int>, id: Int): Set<Int> {
    val slot = profileAwards.getOrNull(id - 1)?.slot ?: return current
    return if (id in current) current - id
    else current.filterTo(mutableSetOf()) { profileAwards.getOrNull(it - 1)?.slot != slot } + id
}

internal fun profileRoutes(
    totals: List<RouteTotals>, uid: String?, legacy: Boolean
): List<RouteTotals> = totals.filter {
    val row = it.route
    row.confirmed && row.deletedAt == null &&
        (if (row.accountUid == null) legacy else row.accountUid == uid)
}.distinctBy { it.route.id }.sortedWith(compareBy({ it.route.routeDate }, { it.route.id }))

/**
 * Rebuild counters from confirmed, live records rather than incrementing on scan.
 * The only monotone state is the first unlock date of a garment, per profile.
 */
internal fun calculateProfile(
    routes: List<RouteTotals>, shifts: List<ShiftEntity>, orders: Map<Long, List<OrderEntity>>,
    mileage: Map<Long, Double>, tags: Map<Pair<String, String>, Set<Flag>>,
    month: YearMonth, saved: Map<Int, String>
): ProfileProgress {
    val unlocked = saved.toMutableMap()
    val values = ProfileMetric.entries.associateWith { 0 }.toMutableMap()
    val closed = shifts.asSequence().filter {
        it.deletedAt == null && (it.status == ShiftStatus.COMPLETE || it.status == ShiftStatus.PARTIAL)
    }.mapTo(hashSetOf()) { it.id }
    val worked = hashSetOf<Long>()
    val tippedDays = hashSetOf<String>()
    val homes = hashMapOf<String, Int>()
    val marked = hashSetOf<String>()
    var km = 0.0
    var monthly = 0
    val prefix = month.toString() + "-"
    fun add(metric: ProfileMetric, n: Int = 1) {
        values[metric] = values.getValue(metric) + n
    }
    for (row in routes) {
        val route = row.route
        val date = route.routeDate
        if (row.factual <= 0) continue
        if (date.startsWith(prefix)) monthly += row.factual
        add(ProfileMetric.TOTAL, row.factual)
        if (route.shiftId in closed) worked.add(route.shiftId)
        values[ProfileMetric.SHIFTS] = worked.size
        when (route.routeType) {
            RouteType.OT -> add(ProfileMetric.OT)
            RouteType.REGION -> add(ProfileMetric.REGION)
            RouteType.EXPRESS -> Unit
        }
        values[ProfileMetric.BOTH] = minOf(values.getValue(ProfileMetric.OT), values.getValue(ProfileMetric.REGION))
        if (route.finishedAt != null) {
            km += mileage[route.id]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            values[ProfileMetric.DISTANCE] = (km + 1e-8).toInt()
        }
        // Historical merged rows form a single paid delivery. Bags and tips are summed.
        val seen = hashSetOf<Long>()
        val groups = orders[route.id].orEmpty().filter {
            it.deletedAt == null && it.routeId == route.id && seen.add(it.id)
        }.groupBy { it.mergeGroupId?.let { group -> -group } ?: it.id }
        for (clients in groups.values) {
            add(ProfileMetric.BAGS, clients.sumOf { it.packages.coerceAtLeast(0) })
            if (clients.any { it.tipHellers > 0L }) {
                add(ProfileMetric.TIPPED)
                tippedDays.add(date)
                values[ProfileMetric.TIPDAYS] = tippedDays.size
            }
            val key = AddressHints.canonical(clients.first().rawAddress)
            if (key.isEmpty() || !key.any(Char::isDigit) || !key.any(Char::isLetter)) continue
            val visits = (homes[key] ?: 0) + 1
            homes[key] = visits
            values[ProfileMetric.REPEAT] = maxOf(visits, values.getValue(ProfileMetric.REPEAT))
            val flags = tags[key to date].orEmpty()
            if (flags.isNotEmpty()) marked.add(key)
            values[ProfileMetric.MARKED] = marked.size
            if (Flag.NO_LIFT in flags && Flag.LIFT !in flags) add(ProfileMetric.STAIRS)
        }
        for (award in profileAwards) {
            if (values.getValue(award.metric) >= award.target) unlocked.putIfAbsent(award.id, date)
        }
    }
    return ProfileProgress(values.getValue(ProfileMetric.TOTAL), monthly, values, unlocked)
}

private val awardLock = Any()

internal suspend fun profileProgress(
    context: Context, repo: CourierRepository, uid: String?
): ProfileProgress = withContext(Dispatchers.IO) {
    val pref = profilePrefs(context, uid)
    val addresses = AddressStore.get(context, uid)
    val totals = profileRoutes(repo.dao.reportRoutes(), uid, legacyOwner(context, uid))
    val dates = totals.associate { it.route.id to it.route.routeDate }
    val rows = if (dates.isEmpty()) emptyMap() else
        repo.dao.rewardOrders().asSequence().filter { it.routeId in dates }.groupBy { it.routeId }
    val tags = mutableMapOf<Pair<String, String>, Set<Flag>>()
    val ids = mutableMapOf<String, String>()
    for ((id, deliveries) in rows) {
        ensureActive()
        val date = dates.getValue(id)
        for (order in deliveries) {
            val key = AddressHints.canonical(order.rawAddress)
            if (key.isEmpty() || (key to date) in tags) continue
            val addressId = ids.getOrPut(key) { AddressHints.id(key) }
            tags[key to date] = try {
                addresses.tagHistory(addressId, date)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Inaccessible personal tags must not suppress unrelated awards.
                emptySet()
            }
        }
    }
    val result = calculateProfile(totals, repo.dao.reportShifts(), rows,
        KurierXFeatureStore(context).routeMileageSnapshot(), tags, YearMonth.now(), profileUnlocked(context, uid))
    ensureActive()
    synchronized(awardLock) {
        val previous = profileUnlocked(context, uid)
        val new = result.unlocks.filterKeys { it !in previous }
        if (new.isNotEmpty()) {
            val edit = pref.edit()
            for ((id, date) in new) edit.putString("award_" + id, date)
            edit.apply()
        }
        result.copy(unlocks = previous + new)
    }
}
