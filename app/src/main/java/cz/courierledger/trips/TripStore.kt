package cz.courierledger.trips

import androidx.room.withTransaction
import cz.courierledger.db.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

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

    suspend fun discard(draft: TripDraft) = db.withTransaction {
        check(dao.clearDraft(draft.shiftId, draft.token) == 1) { "Черновик уже изменён" }
    }

    suspend fun finish(draft: TripDraft, checked: List<Stop>): Long = db.withTransaction {
        val shift = dao.activeShift()
        check(shift != null && shift.id == draft.shiftId) { "Смена изменилась" }
        val current = dao.draft(shift.id)
        check(current == draft) { "Трасса уже закрыта или изменена" }
        RouteCheck.validate(checked, draft.expected, true)
        val planned = decode(draft)
        require(checked.indices.all { i -> checked[i].key == planned[i].key }) { "Изменился порядок адресов" }
        val now = System.currentTimeMillis()
        val id = dao.insertRoute(RouteEntity(shiftId = shift.id, routeDate = shift.date, routeType = draft.routeType,
            warehouse = draft.warehouse, reportedOrderCount = draft.expected, startedAt = draft.startedAt,
            finishedAt = now, confirmed = true, source = DataSource.USER_CORRECTION))
        val delivered = checked.filterNot { it.cancelled }
        for (row in delivered) {
            val customer = dao.insertCustomer(CustomerEntity(firstName = "", lastName = "",
                displayAddress = row.address.trim(), normalizedAddress = row.key))
            dao.insertOrder(OrderEntity(routeId = id, customerId = customer, normalizedAddress = row.key,
                rawAddress = row.address.trim(), packages = row.bags, tipHellers = requireNotNull(row.tip),
                source = DataSource.USER_CORRECTION))
        }
        check(dao.clearDraft(shift.id, draft.token) == 1)
        dao.audit(AuditLogEntity(action = "TRIP_COMPLETE", entityType = "Route", entityId = id.toString(),
            oldValue = "plan=${draft.expected}", newValue = "delivered=${delivered.size}, cancelled=${checked.count { it.cancelled }}",
            source = DataSource.USER_CORRECTION))
        id
    }

    companion object {
        private fun encode(rows: List<Stop>) = JSONArray().apply {
            for (row in rows) put(JSONObject().put("address", row.address.trim()).put("bags", row.bags))
        }.toString()

        fun decode(draft: TripDraft): List<Stop> {
            val a = JSONArray(draft.stopsJson)
            return List(a.length()) { i ->
                val row = a.getJSONObject(i)
                Stop(row.getString("address"), row.getInt("bags"))
            }
        }
    }
}
