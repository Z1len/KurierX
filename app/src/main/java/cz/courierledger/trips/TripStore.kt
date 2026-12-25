package cz.courierledger.trips

import androidx.room.withTransaction
import cz.courierledger.db.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// A scan is a local plan until departure. It must not start GPS, the trip timer or payroll.
internal val TripDraft.preparing: Boolean get() = startedAt == 0L

internal data class ScanPlan(
    val shiftId: Long, val token: String, val type: RouteType, val warehouse: Warehouse,
    val count: Int, val rows: List<Stop>, val remainingKm: Int?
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
    }) { "После выезда нельзя менять адреса и порядок доставок." }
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
    cargo = cargo.trim().ifBlank { null }, source = DataSource.USER_CORRECTION
)

/** Drafts use the same encrypted Room database as shifts. They never enter payroll. */
class TripStore(private val db: AppDatabase) {
    private val dao = db.courierDao()

    fun observe(shiftId: Long) = dao.watchDraft(shiftId)

    internal suspend fun savePlan(plan: ScanPlan): Unit = db.withTransaction {
        val stored = dao.draft(plan.shiftId)
        // A delayed camera snapshot can never replace a started trip or another scan.
        if (!plan.canSaveOver(stored)) return@withTransaction
        if (plan.rows.isEmpty()) {
            if (stored != null) dao.clearDraft(plan.shiftId, plan.token)
            return@withTransaction
        }
        check(dao.activeShift()?.id == plan.shiftId) { "Смена изменилась" }
        val record = TripDraft(plan.shiftId, plan.token, plan.type, plan.warehouse,
            plan.expected, 0L, encode(plan.rows, remainingKm = plan.remainingKm))
        if (stored == null) dao.insertDraft(record)
        else if (stored != record) check(dao.updateDraft(record) == 1)
    }

    internal suspend fun discardPlan(shiftId: Long, token: String): Unit = db.withTransaction {
        val stored = dao.draft(shiftId) ?: return@withTransaction
        check(stored.preparing && stored.token == token) { "Трасса уже изменилась" }
        check(dao.clearDraft(shiftId, token) == 1)
    }

    suspend fun start(shiftId: Long, type: RouteType, warehouse: Warehouse, expected: Int, stops: List<Stop>,
                      planToken: String? = null) =
        db.withTransaction {
            require(dao.activeShift()?.id == shiftId) { "Смена изменилась" }
            val stored = dao.draft(shiftId)
            require(stored == null || stored.preparing && stored.token == planToken) { "Сначала заверши предыдущую трассу" }
            RouteCheck.validate(stops, expected, false)
            if (stored != null) check(dao.clearDraft(shiftId, stored.token) == 1)
            dao.insertDraft(TripDraft(shiftId, UUID.randomUUID().toString(), type, warehouse,
                expected, System.currentTimeMillis(), encode(stops)))
        }

    suspend fun rememberReview(draft: TripDraft, rows: List<Stop>, selected: Int, reviewing: Boolean): Unit = db.withTransaction {
        if (draft.preparing) return@withTransaction
        val current = dao.draft(draft.shiftId) ?: return@withTransaction
        if (current.preparing || current.token != draft.token) return@withTransaction
        val data = encode(rows, selected, reviewing)
        if (current.stopsJson == data) return@withTransaction
        // Never replace the departure addresses with the data we intend to verify at finish.
        rows.requireOriginalAddresses(decode(current))
        check(dao.saveReview(current.shiftId, current.token, data) == 1) { "Трасса уже изменилась" }
    }

    suspend fun discard(draft: TripDraft) = db.withTransaction {
        check(dao.clearDraft(draft.shiftId, draft.token) == 1) { "Черновик уже изменён" }
    }

    suspend fun finish(draft: TripDraft, checked: List<Stop>): Long = db.withTransaction {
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
        val id = dao.insertRoute(RouteEntity(shiftId = shift.id, routeDate = shift.date, routeType = draft.routeType,
            warehouse = draft.warehouse, reportedOrderCount = delivered.size, startedAt = draft.startedAt,
            finishedAt = now, confirmed = true, source = DataSource.USER_CORRECTION))
        for (row in delivered) {
            val normalized = cz.courierledger.domain.AddressNormalizer.normalize(row.address)
            val customer = dao.insertCustomer(CustomerEntity(firstName = row.firstName.trim(), lastName = row.lastName.trim(),
                displayAddress = row.address.trim(), normalizedAddress = normalized))
            dao.insertOrder(row.toSavedOrder(id, customer, normalized))
        }
        check(dao.clearDraft(shift.id, draft.token) == 1)
        dao.audit(AuditLogEntity(action = "TRIP_COMPLETE", entityType = "Route", entityId = id.toString(),
            oldValue = "plan=${draft.expected}", newValue = "delivered=${delivered.size}, cancelled=${checked.count { it.cancelled }}",
            source = DataSource.USER_CORRECTION))
        id
    }

    companion object {
        private fun encode(rows: List<Stop>, selected: Int = 0, reviewing: Boolean = false, remainingKm: Int? = null) = JSONArray().apply {
            rows.forEachIndexed { index, row ->
                put(JSONObject().apply {
                    put("address", row.address.trim())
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
                    row.optString("floor",""), if (row.has("suggestedTip")) row.getLong("suggestedTip") else null)
            }
        }
    }
}
