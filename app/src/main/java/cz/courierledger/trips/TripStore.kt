package cz.courierledger.trips

import androidx.room.withTransaction
import cz.courierledger.fuel.Geo
import cz.courierledger.fuel.Finder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import cz.courierledger.db.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// A scan is a local plan until departure. It must not start GPS, the trip timer or payroll.
internal val TripDraft.preparing: Boolean get() = startedAt == 0L

internal data class ScanPlan(
    val shiftId: Long, val token: String, val type: RouteType, val warehouse: Warehouse,
    val count: Int, val rows: List<Stop>, val remainingKm: Int?, val correctionRevision: Long = 0L
) {
    // Zero means "ask for the count again". Never promote a partial scan to a
    // complete trip merely because the user cleared the counter during editing.
    val expected get() = count.takeIf { it in 1..999 && it >= rows.size } ?: 0
    fun canSaveOver(stored: TripDraft?) = stored == null ||
        (stored.shiftId == shiftId && stored.preparing && stored.token == token)
}

internal fun List<Stop>.requireOriginalAddresses(planned: List<Stop>) {
    require(size == planned.size && indices.all { index ->
        this[index].key == planned[index].key && this[index].address == planned[index].address
    }) { "Список изменился. Открой заказ заново и проверь адрес." }
}

// Only an explicit edit may change a live address. Neither a camera snapshot nor
// a history reconciliation may reorder the route, delete rows or undo an edit.
internal fun List<Stop>.correctedStop(index: Int, edited: Stop): List<Stop> {
    val original = getOrNull(index) ?: throw DraftChanged()
    val address = edited.address.trim()
    require(edited.key.isNotBlank() && address.length <= 200) { "Проверь адрес" }
    return toMutableList().apply {
        this[index] = edited.copy(address = address,
            addressEdited = original.addressEdited || address != original.address)
    }
}

internal fun List<Stop>.moveOrder(from: Int, to: Int): List<Stop> {
    if (from !in indices || to !in indices || from == to) return this
    // Positions distinguish two deliveries even when their addresses and names match.
    return toMutableList().apply { add(to, removeAt(from)) }
}

// The signed Room column stores the exact count or UNKNOWN_BAGS, just like the draft.
internal fun Stop.toSavedOrder(routeId: Long, customerId: Long, normalized: String) = OrderEntity(
    routeId = routeId, customerId = customerId, normalizedAddress = normalized,
    rawAddress = address.trim(), packages = bags, tipHellers = requireNotNull(tip),
    cargo = cargo.trim().ifBlank { null }, source = DataSource.USER_CORRECTION,
    deliveryFloor = floor.ifBlank { null }, deliveryWindow = window.ifBlank { null }
)

internal class DraftChanged : IllegalStateException(
    "Трасса изменилась. Открываю сохранённый список."
)

// A retry of the same departure is a refresh, never a new ring or a timer reset.
internal enum class Departure { CREATE, PROMOTE, RESUME, CONFLICT }

internal fun departure(shiftId: Long, token: String?, stored: TripDraft?): Departure = when {
    stored == null -> Departure.CREATE
    stored.shiftId != shiftId || token == null || stored.token != token -> Departure.CONFLICT
    stored.preparing -> Departure.PROMOTE
    else -> Departure.RESUME
}

/** Drafts use the same encrypted Room database as shifts. They never enter payroll. */
class TripStore(private val db: AppDatabase) {
    private val dao = db.courierDao()

    // A write can complete before Room delivers its invalidation. On every lifecycle
    // change, rejection or return to the foreground re-subscribe for a fresh first row.
    private val revision = MutableStateFlow(0L)
    internal fun refresh() { revision.update { it + 1 } }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observe(shiftId: Long) = revision.flatMapLatest { dao.watchDraft(shiftId) }
        .distinctUntilChanged()

    private suspend fun <T> change(block: suspend () -> T): T =
        try { db.withTransaction { block() } } finally { refresh() }

    internal suspend fun savePlan(plan: ScanPlan, afterWrite: suspend () -> Unit = {}): Boolean = db.withTransaction {
        val stored = dao.draft(plan.shiftId)
        // A delayed camera snapshot can never replace a started trip or another scan.
        if (!plan.canSaveOver(stored)) return@withTransaction false
        if (plan.rows.isEmpty()) {
            if (stored != null) check(dao.clearDraft(plan.shiftId, plan.token) == 1)
            return@withTransaction true
        }
        check(dao.activeShift()?.id == plan.shiftId) { "Смена изменилась" }
        val record = TripDraft(plan.shiftId, plan.token, plan.type, plan.warehouse,
            plan.expected, 0L, encode(plan.rows, remainingKm = plan.remainingKm, points = positions(stored)))
        if (stored == null) dao.insertDraft(record)
        else if (stored != record) check(dao.updateDraft(record) == 1)
        // Check the token and stage the write before moving marks. Any transfer error
        // aborts this Room transaction, so the courier may safely retry from the editor.
        afterWrite()
        true
    }.also { saved -> if (!saved) refresh() }

    internal suspend fun discardPlan(shiftId: Long, token: String): Unit = change {
        val stored = dao.draft(shiftId) ?: return@change
        if (!stored.preparing || stored.token != token) throw DraftChanged()
        check(dao.clearDraft(shiftId, token) == 1)
    }

    suspend fun start(shiftId: Long, type: RouteType, warehouse: Warehouse, expected: Int, stops: List<Stop>,
                      planToken: String? = null): Unit =
        change {
            require(dao.activeShift()?.id == shiftId) { "Смена изменилась" }
            val stored = dao.draft(shiftId)
            val action = departure(shiftId, planToken, stored)
            if (action == Departure.CONFLICT) throw DraftChanged()
            if (action == Departure.RESUME) return@change
            RouteCheck.validate(stops, expected, false)
            // Preserve identity as a saved plan becomes a trip. A delayed save or
            // discard still has to pass the preparing check inside its transaction.
            val record = TripDraft(shiftId, planToken ?: UUID.randomUUID().toString(), type, warehouse,
                expected, System.currentTimeMillis(), encode(stops, points = positions(stored)))
            if (action == Departure.CREATE) dao.insertDraft(record)
            else check(dao.updateDraft(record) == 1)
        }

    // A long run can outlive the geocoder cache or even the process.
    // Patch a fresh row in the same transaction, never a camera or UI snapshot.
    internal suspend fun rememberPoints(shiftId: Long, token: String, points: Map<String, Geo>) = db.withTransaction {
        val current = dao.draft(shiftId) ?: return@withTransaction
        if (current.token != token) return@withTransaction
        val rows = JSONArray(current.stopsJson)
        var changed = false
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val point = points[row.getString("address")] ?: continue
            if (row.optDouble("lat") == point.lat && row.optDouble("lon") == point.lon) continue
            row.put("lat",point.lat).put("lon",point.lon)
            changed = true
        }
        if (changed) check(dao.saveReview(shiftId,token,rows.toString()) == 1)
    }

    suspend fun rememberReview(draft: TripDraft, rows: List<Stop>, selected: Int, reviewing: Boolean): Unit = db.withTransaction {
        if (draft.preparing) return@withTransaction
        val current = dao.draft(draft.shiftId)
        if (current == null || current.preparing || current.token != draft.token) {
            refresh()
            return@withTransaction
        }
        val data = encode(rows, selected, reviewing, points = positions(current))
        if (current.stopsJson == data) return@withTransaction
        // The current addresses include any explicit corrections made by the courier.
        rows.requireOriginalAddresses(decode(current))
        check(dao.saveReview(current.shiftId, current.token, data) == 1) { "Трасса уже изменилась" }
    }

    internal suspend fun correctStop(draft: TripDraft, before: List<Stop>, index: Int, edited: Stop,
                                     selected: Int, reviewing: Boolean,
                                     afterWrite: suspend () -> Unit = {}): List<Stop> = change {
        val current = dao.draft(draft.shiftId)
        if (current == null || current.preparing || current.token != draft.token ||
            current.startedAt != draft.startedAt || dao.activeShift()?.id != draft.shiftId) throw DraftChanged()
        before.requireOriginalAddresses(decode(current))
        val updated = before.correctedStop(index, edited)
        RouteCheck.validate(updated, current.expected, false)
        // Coordinates are keyed by the exact address, never by position.
        val data = encode(updated, selected, reviewing, points = positions(current))
        if (dao.saveReview(current.shiftId, current.token, data) != 1) throw DraftChanged()
        afterWrite()
        updated
    }

    suspend fun discard(draft: TripDraft) = change {
        val current = dao.draft(draft.shiftId) ?: return@change
        if (current.token != draft.token || current.startedAt != draft.startedAt) throw DraftChanged()
        check(dao.clearDraft(draft.shiftId, draft.token) == 1)
    }

    suspend fun finish(draft: TripDraft, checked: List<Stop>): Long = change {
        val shift = dao.activeShift()
        check(shift != null && shift.id == draft.shiftId) { "Смена изменилась" }
        val current = dao.draft(shift.id)
        check(current != null && !current.preparing && current.token == draft.token) { "Трасса уже закрыта или изменена" }
        RouteCheck.validate(checked, draft.expected, true)
        val previous = dao.dayOrders(shift.date).mapNotNull { it.cargo?.let(RouteCheck::cargoKey) }.toSet()
        RouteCheck.checkCargo(checked, previous)
        checked.requireOriginalAddresses(decode(current))
        val delivered = RouteCheck.delivered(checked)
        val now = System.currentTimeMillis()
        val id = dao.insertRoute(RouteEntity(shiftId = shift.id, accountUid=cz.courierledger.addresses.currentUid(), routeDate = shift.date, routeType = draft.routeType,
            warehouse = draft.warehouse, reportedOrderCount = delivered.size, startedAt = draft.startedAt,
            finishedAt = now, confirmed = true, source = DataSource.USER_CORRECTION))
        val points = positions(current)
        for (row in delivered) {
            val normalized = cz.courierledger.domain.AddressNormalizer.normalize(row.address)
            val customer = dao.insertCustomer(CustomerEntity(firstName = row.firstName.trim(), lastName = row.lastName.trim(),
                displayAddress = row.address.trim(), normalizedAddress = normalized))
            val point = points[row.address.trim()] ?: Finder.cachedAddress(row.address)
            dao.insertOrder(row.toSavedOrder(id, customer, normalized).copy(latitude=point?.lat,longitude=point?.lon))
        }
        check(dao.clearDraft(shift.id, draft.token) == 1)
        dao.audit(AuditLogEntity(action = "TRIP_COMPLETE", entityType = "Route", entityId = id.toString(),
            oldValue = "plan=${draft.expected}", newValue = "delivered=${delivered.size}, cancelled=${checked.count { it.cancelled }}",
            source = DataSource.USER_CORRECTION))
        id
    }

    companion object {
        private fun positions(draft: TripDraft?): Map<String,Geo> = buildMap {
            if (draft != null) {
                val rows = JSONArray(draft.stopsJson)
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val lat = row.optDouble("lat")
                    val lon = row.optDouble("lon")
                    if (lat in -90.0..90.0 && lon in -180.0..180.0)
                        put(row.getString("address"),Geo(lat,lon))
                }
            }
        }

        private fun encode(rows: List<Stop>, selected: Int = 0, reviewing: Boolean = false, remainingKm: Int? = null,
                           points: Map<String,Geo> = emptyMap()) = JSONArray().apply {
            rows.forEachIndexed { index, row ->
                put(JSONObject().apply {
                    put("address", row.address.trim())
                    if (row.addressEdited) put("addressEdited", true)
                    (points[row.address.trim()] ?: Finder.cachedAddress(row.address))?.let {
                        put("lat",it.lat)
                        put("lon",it.lon)
                    }
                    put("bags", row.bags)
                    if (row.floor.isNotBlank()) put("floor",row.floor)
                    row.suggestedTip?.let { put("suggestedTip",it) }
                    if (row.window.isNotBlank()) put("window", row.window)
                    if (row.firstName.isNotBlank()) put("firstName", row.firstName.trim())
                    if (row.lastName.isNotBlank()) put("lastName", row.lastName.trim())
                    if (index == 0) { put("selected", selected); put("review", reviewing) }
                    if (index == 0 && remainingKm != null) put("remainingKm", remainingKm)
                    row.tip?.let { put("tip", it) }
                    if (row.cancelled) put("cancelled", true)
                    if (row.cargo.isNotBlank()) put("cargo", row.cargo)
                })
            }
        }.toString()

        fun remainingKm(draft: TripDraft) = JSONArray(draft.stopsJson).optJSONObject(0)
            ?.optInt("remainingKm", -1)?.takeIf { it >= 0 }

        fun selected(draft: TripDraft) = JSONArray(draft.stopsJson).optJSONObject(0)
            ?.optInt("selected", 0)?.coerceIn(0, (draft.expected - 1).coerceAtLeast(0)) ?: 0

        fun reviewing(draft: TripDraft) = JSONArray(draft.stopsJson).optJSONObject(0)
            ?.optBoolean("review", false) ?: false

        fun decode(draft: TripDraft): List<Stop> {
            val a = JSONArray(draft.stopsJson)
            return List(a.length()) { i ->
                val row = a.getJSONObject(i)
                Stop(row.getString("address"), row.optInt("bags", UNKNOWN_BAGS),
                    if (row.has("tip")) row.getLong("tip") else null,
                    row.optBoolean("cancelled", false), row.optString("cargo", ""),
                    row.optString("firstName", ""), row.optString("lastName", ""), row.optString("window", ""),
                    row.optString("floor",""), if (row.has("suggestedTip")) row.getLong("suggestedTip") else null,
                    addressEdited = row.optBoolean("addressEdited", false))
            }
        }
    }
}
