package cz.courierledger.trips

import androidx.room.withTransaction
import cz.courierledger.db.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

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

    suspend fun start(shiftId: Long, type: RouteType, warehouse: Warehouse, expected: Int, stops: List<Stop>) =
        db.withTransaction {
            require(dao.activeShift()?.id == shiftId) { "Смена изменилась" }
            require(dao.draft(shiftId) == null) { "Сначала заверши предыдущую трассу" }
            RouteCheck.validate(stops, expected, false)
            dao.insertDraft(TripDraft(shiftId, UUID.randomUUID().toString(), type, warehouse,
                expected, System.currentTimeMillis(), encode(stops)))
        }

    suspend fun rememberReview(draft: TripDraft, rows: List<Stop>, selected: Int, reviewing: Boolean) {
        if (rows.size != draft.expected) return
        val data = encode(rows, selected, reviewing)
        if (dao.draft(draft.shiftId)?.stopsJson != data) dao.saveReview(draft.shiftId, draft.token, data)
    }

    suspend fun discard(draft: TripDraft) = db.withTransaction {
        check(dao.clearDraft(draft.shiftId, draft.token) == 1) { "Черновик уже изменён" }
    }

    suspend fun finish(draft: TripDraft, checked: List<Stop>): Long = db.withTransaction {
        val shift = dao.activeShift()
        check(shift != null && shift.id == draft.shiftId) { "Смена изменилась" }
        val current = dao.draft(shift.id)
        check(current != null && current.token == draft.token) { "Трасса уже закрыта или изменена" }
        RouteCheck.validate(checked, draft.expected, true)
        val previous = dao.dayOrders(shift.date).mapNotNull { it.cargo?.let(RouteCheck::cargoKey) }.toSet()
        RouteCheck.checkCargo(checked, previous)
        val planned = decode(current)
        require(checked.indices.all { i -> checked[i].key == planned[i].key }) { "Изменился порядок адресов" }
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
        private fun encode(rows: List<Stop>, selected: Int = 0, reviewing: Boolean = false) = JSONArray().apply {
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
                    row.tip?.let { put("tip", it) }
                    if (row.cancelled) put("cancelled", true)
                    if (row.cargo.isNotBlank()) put("cargo", row.cargo)
                })
            }
        }.toString()

        fun selected(draft: TripDraft) = JSONArray(draft.stopsJson).optJSONObject(0)
            ?.optInt("selected", 0)?.coerceIn(0, draft.expected - 1) ?: 0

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
