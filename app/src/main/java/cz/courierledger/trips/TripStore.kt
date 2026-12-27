package cz.courierledger.trips

import androidx.room.withTransaction
import cz.courierledger.domain.KurierXFeatureStore
import cz.courierledger.fuel.Geo
import cz.courierledger.fuel.Finder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
    val count: Int, val rows: List<Stop>, val remainingKm: Double?, val correctionRevision: Long = 0L,
    val mileageEdited: Boolean = false
) {
    // Zero means "ask for the count again". Never promote a partial scan to a
    // complete trip merely because the user cleared the counter during editing.
    val expected get() = count.takeIf { it in 1..999 && it >= rows.size } ?: 0
    val hasPlan get() = rows.isNotEmpty() || expected > 0 || remainingKm != null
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
class TripStore(private val db: AppDatabase, private val features: KurierXFeatureStore, context: android.content.Context? = null) {
    private val clock = context?.let(::ShiftClock)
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
        if (!plan.hasPlan) {
            if (stored != null) check(dao.clearDraft(plan.shiftId, plan.token) == 1)
            return@withTransaction true
        }
        check(dao.activeShift()?.id == plan.shiftId) { "Смена изменилась" }
        val record = TripDraft(plan.shiftId, plan.token, plan.type, plan.warehouse,
            plan.expected, 0L, encode(plan.rows, remainingKm = plan.remainingKm, mileageEdited = plan.mileageEdited,
                points = positions(stored)))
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
                      planToken: String? = null, remainingKm: Double? = null, mileageEdited: Boolean? = null): Unit =
        change {
            require(dao.activeShift()?.id == shiftId) { "Смена изменилась" }
            val stored = dao.draft(shiftId)
            val action = departure(shiftId, planToken, stored)
            if (action == Departure.CONFLICT) throw DraftChanged()
            if (action == Departure.RESUME) return@change
            RouteCheck.validate(stops, expected, false)
            // Preserve identity as a saved plan becomes a trip. A delayed save or
            // discard still has to pass the preparing check inside its transaction.
            // A caller promoting by token alone inherits the saved reading. An explicit
            // UI snapshot (including a cleared value) wins over any earlier autosave.
            val prior = stored?.takeIf { remainingKm == null && mileageEdited == null }
            val record = TripDraft(shiftId, planToken ?: UUID.randomUUID().toString(), type, warehouse,
                expected, System.currentTimeMillis(), encode(stops,
                    remainingKm = remainingKm ?: prior?.let(TripStore::remainingKm),
                    mileageEdited = mileageEdited ?: prior?.let(TripStore::mileageEdited) ?: false,
                    points = positions(stored)))
            if (action == Departure.CREATE) dao.insertDraft(record)
            else check(dao.updateDraft(record) == 1)
        }

    // A long run can outlive the geocoder cache or even the process.
    // Patch a fresh row in the same transaction, never a camera or UI snapshot.
    internal suspend fun rememberPoints(shiftId: Long, token: String, points: Map<String, Geo>) = db.withTransaction {
        val current = dao.draft(shiftId) ?: return@withTransaction
        if (current.token != token) return@withTransaction
        val rows = stopArray(current)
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
        val data = encode(rows, selected, reviewing, remainingKm(current), mileageEdited(current), positions(current))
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
        val data = encode(updated, selected, reviewing, remainingKm(current), mileageEdited(current), positions(current))
        if (dao.saveReview(current.shiftId, current.token, data) != 1) throw DraftChanged()
        afterWrite()
        updated
    }

    suspend fun discard(draft: TripDraft) = change {
        val current = dao.draft(draft.shiftId) ?: return@change
        if (current.token != draft.token || current.startedAt != draft.startedAt) throw DraftChanged()
        check(dao.clearDraft(draft.shiftId, draft.token) == 1)
    }.also { clock?.reset(draft) }

    suspend fun finish(draft: TripDraft, checked: List<Stop>): Long = withContext(NonCancellable) {
        val id = complete(draft, checked)
        clock?.finish(draft, id)
        syncMileage()
        id
    }

    private suspend fun complete(draft: TripDraft, checked: List<Stop>): Long = change {
        val shift = dao.activeShift()
        check(shift != null && shift.id == draft.shiftId) { "Смена изменилась" }
        val current = dao.draft(shift.id)
        check(current != null && !current.preparing && current.token == draft.token &&
            current.startedAt == draft.startedAt) { "Трасса уже закрыта или изменена" }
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
        // The mileage and the route are committed together. Never publish preference
        // data for a rolled-back insert whose route ID could be reused on retry.
        remainingKm(current)?.let { km ->
            dao.audit(AuditLogEntity(action = "ROUTE_KM_PENDING", entityType = "Route", entityId = id.toString(),
                oldValue = null, newValue = km.toString(),
                source = if (mileageEdited(current)) DataSource.USER_CORRECTION else DataSource.OCR))
        }
        dao.audit(AuditLogEntity(action = "TRIP_COMPLETE", entityType = "Route", entityId = id.toString(),
            oldValue = "plan=${draft.expected}", newValue = "delivered=${delivered.size}, cancelled=${checked.count { it.cancelled }}",
            source = DataSource.USER_CORRECTION))
        id
    }

    // A kill between the Room commit and the preferences commit leaves a retryable
    // record. The idempotent write also protects any mileage edited in the meantime.
    internal suspend fun syncMileage() = withContext(Dispatchers.IO) {
        try {
            for (record in dao.pendingRouteMileage()) {
                val routeId = record.entityId.toLongOrNull() ?: continue
                val km = record.newValue?.toDoubleOrNull()?.takeIf { it in 0.0..KurierXFeatureStore.MAX_REASONABLE_KM }
                    ?: continue
                if (features.saveRouteKmIfMissing(routeId, km)) dao.markMileageSaved(record.id)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // The route is already closed. Retrying finish would be incorrect.
            android.util.Log.w("TripStore", "Route mileage sync deferred until next launch")
        }
    }

    /** A day import and draft consumption are atomic. Rescans of a saved day cannot create another payroll. */
    internal suspend fun confirmHistory(plan: ScanPlan, runs: List<DayRun>) = change {
        val shift = dao.activeShift()
        check(shift != null && shift.id == plan.shiftId && clock?.simple(shift.id) == true) { "Смена изменилась." }
        val draft = dao.draft(shift.id)
        if (!plan.canSaveOver(draft)) throw DraftChanged()
        val uid = cz.courierledger.addresses.currentUid()
        check(dao.routesForShift(shift.id).isEmpty() && dao.dayOrders(shift.date).isEmpty()) {
            "Этот день уже учтён. Для правок открой закрытые трассы."
        }
        val groups = dailyGroups(plan.rows,runs)
        val now = System.currentTimeMillis()
        val date = java.time.LocalDate.parse(shift.date)
        val zone = java.time.ZoneId.systemDefault()
        fun at(minute: Int) = date.atTime(minute / 60,minute % 60).atZone(zone).toInstant().toEpochMilli()
        val first = groups.flatMap { it.second }.mapNotNull { it.completionMinute() }.minOrNull()?.let { at(it) }
        if (first != null && first < (shift.startedAt ?: now)) dao.updateShift(shift.copy(startedAt=first))
        groups.forEachIndexed { index, (type, group) ->
            val start = group.first().completionMinute()?.let { at(it) }
            val end = group.last().completionMinute()?.let { at(it) }
            require((start ?: now) <= now && (end ?: now) <= now) { "Проверь время доставки." }
            val id = dao.insertRoute(RouteEntity(shiftId=shift.id, accountUid=uid, routeDate=shift.date,
                routeType=type, warehouse=plan.warehouse, reportedOrderCount=group.size, confirmed=true,
                source=DataSource.IMPORT, externalRouteId="history-${shift.id}-$index",
                startedAt=start, finishedAt=end ?: now))
            for (row in group) {
                val normalized=cz.courierledger.domain.AddressNormalizer.normalize(row.address)
                val cid=dao.insertCustomer(CustomerEntity(firstName=row.firstName.trim(), lastName=row.lastName.trim(),
                    displayAddress=row.address.trim(), normalizedAddress=normalized))
                val point=Finder.cachedAddress(row.address)
                dao.insertOrder(row.toSavedOrder(id,cid,normalized).copy(latitude=point?.lat,longitude=point?.lon))
            }
        }
        if (draft != null) check(dao.clearDraft(shift.id,draft.token) == 1)
        check(cz.courierledger.addresses.currentUid()==uid) { "Аккаунт изменился." }
        dao.audit(AuditLogEntity(action="HISTORY_DAY",entityType="Shift",entityId=shift.id.toString(),
            oldValue=null,newValue="routes=${groups.size}",source=DataSource.IMPORT))
        Unit
    }

    internal suspend fun advance(draft: TripDraft, selected: Int): Boolean = db.withTransaction {
        val current = dao.draft(draft.shiftId) ?: return@withTransaction false
        if (current != draft || current.preparing || reviewing(current) || dao.activeShift()?.id != draft.shiftId ||
            selected + 1 >= draft.expected || TripStore.selected(current) != selected) return@withTransaction false
        val rows = stopArray(current)
        rows.getJSONObject(0).put("selected",selected+1)
        dao.saveReview(draft.shiftId,draft.token,rows.toString()) == 1
    }

    companion object {
        internal fun activePoint(draft: TripDraft, index: Int): Pair<String,Geo>? {
            val row=decode(draft).getOrNull(index)?.takeUnless { it.cancelled } ?: return null
            val point = positions(draft)[row.address] ?: Finder.cachedAddress(row.address) ?: return null
            return row.address to point
        }
        internal fun segment(draft: TripDraft, index: Int): Pair<Geo, Geo>? {
            val rows = decode(draft)
            val a = rows.getOrNull(index) ?: return null
            val b = rows.getOrNull(index+1) ?: return null
            if (a.cancelled || b.cancelled || a.streetKey == b.streetKey) return null
            val points = positions(draft)
            val first = points[a.address] ?: Finder.cachedAddress(a.address) ?: return null
            val second = points[b.address] ?: Finder.cachedAddress(b.address) ?: return null
            return first to second
        }

        // Preserve the deployed array representation for every list of customers.
        // A counter-only draft holds a metadata object, never a placeholder delivery.
        private fun stopArray(draft: TripDraft) = if (draft.stopsJson.startsWith('{')) JSONArray()
            else JSONArray(draft.stopsJson)

        private fun metadata(draft: TripDraft): JSONObject? = if (draft.stopsJson.startsWith('{'))
            JSONObject(draft.stopsJson) else JSONArray(draft.stopsJson).optJSONObject(0)

        private fun positions(draft: TripDraft?): Map<String,Geo> = buildMap {
            if (draft != null) {
                val rows = stopArray(draft)
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val lat = row.optDouble("lat")
                    val lon = row.optDouble("lon")
                    if (lat in -90.0..90.0 && lon in -180.0..180.0)
                        put(row.getString("address"),Geo(lat,lon))
                }
            }
        }

        private fun encode(rows: List<Stop>, selected: Int = 0, reviewing: Boolean = false, remainingKm: Double? = null,
                           mileageEdited: Boolean = false, points: Map<String,Geo> = emptyMap()): String {
            require(remainingKm == null || remainingKm in 0.0..KurierXFeatureStore.MAX_REASONABLE_KM) {
                "Проверь километраж трассы"
            }
            val head = JSONObject().apply {
                put("selected", selected)
                put("review", reviewing)
                if (remainingKm != null) {
                    put("remainingKm", remainingKm)
                    if (mileageEdited) put("mileageEdited", true)
                }
            }
            if (rows.isEmpty()) return head.toString()
            val data = JSONArray()
            rows.forEachIndexed { index, row ->
                val obj = if (index == 0) head else JSONObject()
                data.put(obj.apply {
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
                    row.tip?.let { put("tip", it) }
                    if (row.cancelled) put("cancelled", true)
                    if (row.cargo.isNotBlank()) put("cargo", row.cargo)
                })
            }
            return data.toString()
        }

        fun remainingKm(draft: TripDraft): Double? = metadata(draft)?.optDouble("remainingKm")
            ?.takeIf { it in 0.0..KurierXFeatureStore.MAX_REASONABLE_KM }

        internal fun mileageEdited(draft: TripDraft) = metadata(draft)?.optBoolean("mileageEdited", false) ?: false

        fun selected(draft: TripDraft) = metadata(draft)
            ?.optInt("selected", 0)?.coerceIn(0, (draft.expected - 1).coerceAtLeast(0)) ?: 0

        fun reviewing(draft: TripDraft) = metadata(draft)
            ?.optBoolean("review", false) ?: false

        fun decode(draft: TripDraft): List<Stop> {
            val a = stopArray(draft)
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
