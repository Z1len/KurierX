package cz.courierledger.trips

import android.content.Context
import cz.courierledger.db.ShiftEntity
import cz.courierledger.db.TripDraft
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

private val ticks = MutableStateFlow(0L)
@Suppress("UNUSED_PARAMETER")
internal fun timingRevision(context: Context): StateFlow<Long> = ticks
internal fun reportTiming(context: Context, shiftId: Long, routeId: Long): List<Long?> =
    ShiftClock(context).read(shiftId, routeId).values

/** Missing times stay unknown. In particular financial confirmation does not mean arrival. */
internal data class Stamps(
    val queue: Long? = null, val ramp: Long? = null, val start: Long? = null, val arrival: Long? = null
) {
    val values get() = listOf(queue, ramp, start, arrival)
    val waiting get() = elapsed(queue, ramp)
    val loading get() = elapsed(ramp, start)
    val outside get() = elapsed(start, arrival)
    fun between(nextQueueOrEnd: Long?) = elapsed(arrival, nextQueueOrEnd)
    fun arrive(now: Long) = if (arrival != null || start == null || start > now) this else copy(arrival = now)
    fun valid(minimum: Long?, maximum: Long?) =
        (listOf(minimum) + values + maximum).filterNotNull().zipWithNext().all { (a,b) -> a <= b }
    fun stored() = values.joinToString("/") { it?.toString().orEmpty() }
    companion object {
        private fun elapsed(a: Long?, b: Long?) =
            if (a == null || b == null || b < a) null else b - a
        fun parse(text: String?): Stamps {
            val p = text.orEmpty().split('/').map { it.toLongOrNull() }
            return Stamps(p.getOrNull(0),p.getOrNull(1),p.getOrNull(2),p.getOrNull(3))
        }
    }
}

/** No names, locations or pay data. Route-specific keys survive corrections and soft deletion. */
internal class ShiftClock(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("kx_shift_stages_v1", Context.MODE_PRIVATE)
    var nextSimple: Boolean
        get() = p.getBoolean("simple", false)
        set(value) { p.edit().putBoolean("simple", value).apply(); changed() }
    var autoNext: Boolean
        get() = p.getBoolean("autoNext", true)
        set(value) { p.edit().putBoolean("autoNext", value).apply(); changed() }
    private fun changed() { ticks.update { it + 1 } }
    fun simple(id: Long) = p.getBoolean("mode.$id", false)
    fun begin(id: Long, time: Long) {
        val simple = nextSimple
        p.edit().putBoolean("mode.$id", simple)
            .putString("live.$id", Stamps(queue = time.takeUnless { simple }).stored())
            .remove("token.$id").apply()
        changed()
    }
    fun read(id: Long, route: Long): Stamps = Stamps.parse(p.getString("route.$id.$route", null))
    fun live(id: Long, draft: TripDraft? = null): Stamps {
        val actual = Stamps.parse(p.getString("live.$id", null))
        if (draft == null) return actual
        return if (draft.token == p.getString("token.$id", null)) actual.copy(start = draft.startedAt)
            else actual.copy(start = draft.startedAt, arrival = null)
    }
    fun save(id: Long, route: Long?, value: Stamps, draft: TripDraft? = null) {
        val key = if (route == null) "live.$id" else "route.$id.$route"
        p.edit().putString(key, value.stored()).apply {
            if (route == null) putString("token.$id", draft?.token)
        }.apply()
        changed()
    }
    fun queue(id: Long, now: Long) {
        if (live(id).values.all { it == null }) save(id, null, Stamps(queue = now))
    }
    fun ramp(id: Long, now: Long): Long? {
        val old = live(id)
        val q = old.queue ?: return null
        if (old.ramp != null || old.start != null || now < q) return null
        save(id, null, old.copy(ramp = now))
        return q.takeIf { now - it >= 3_600_000L }
    }
    fun arrive(draft: TripDraft, now: Long = System.currentTimeMillis()) {
        val old = live(draft.shiftId, draft)
        val updated = old.arrive(now)
        if (updated != old) save(draft.shiftId, null, updated, draft)
    }
    fun visit(draft:TripDraft, address:String, duration:Long) {
        val key = cz.courierledger.addresses.AddressHints.id(address)
        val current = p.getStringSet("seen.${draft.token}",emptySet()).orEmpty()
        if(key !in current) p.edit().putStringSet("seen.${draft.token}",current+key)
            .putLong("span.${draft.token}.$key",duration).apply()
    }
    private fun resolveVisits(draft:TripDraft, route:Long?) {
        val editor=p.edit()
        for(key in p.getStringSet("seen.${draft.token}",emptySet()).orEmpty()) {
            val span="span.${draft.token}.$key"
            val duration=p.getLong(span,0)
            if (route!=null && duration>0) editor.putLong("visit.$route.$key",duration)
            editor.remove(span)
        }
        editor.remove("seen.${draft.token}").apply()
    }
    fun reset(draft: TripDraft) {
        resolveVisits(draft,null)
        val old = live(draft.shiftId, draft)
        save(draft.shiftId, null, old.copy(start = null, arrival = null))
    }
    fun finish(draft: TripDraft, route: Long) {
        resolveVisits(draft,route)
        val id = draft.shiftId
        val old = live(id, draft)
        p.edit().putString("route.$id.$route", old.stored())
            .remove("live.$id").remove("token.$id").apply()
        changed()
    }
}

/** Accept only actual movement from a confirmed stop to a different building. */
internal class NextClient {
    private var near = 0
    private var leaving = false
    private var approach = 0
    private var previous = Double.NaN
    private var previousTime = 0L

    fun observe(time: Long, accuracy: Double, distance: Double, next: Double, gap: Double): Boolean {
        if (time <= previousTime) return false
        if (time - previousTime > 100_000L || accuracy !in 0.0..35.0 ||
            gap < 135 || !gap.isFinite() || !distance.isFinite() || !next.isFinite()) {
            near = 0; leaving = false; approach = 0; previous = Double.NaN
        }
        previousTime = time
        if (accuracy !in 0.0..35.0 || gap < 135 || !gap.isFinite() ||
            !distance.isFinite() || !next.isFinite()) return false
        if (distance + accuracy <= 90) {
            near++
            leaving = false
            approach = 0
        } else if (near < 2) {
            near = 0
        } else if (distance - accuracy >= 105) {
            if (leaving && next < previous - 14) approach++
            else if (!leaving || next > previous + 10) approach = 0
            leaving = true
        }
        previous = next
        return leaving && approach >= 2 && next + accuracy < 185 && next < distance
    }
}

internal fun visitDurationMs(context: Context, routeId: Long, address: String): Long? {
    val key = cz.courierledger.addresses.AddressHints.id(address)
    return context.applicationContext.getSharedPreferences("kx_shift_stages_v1", Context.MODE_PRIVATE)
        .getLong("visit.$routeId.$key",0).takeIf { it > 0 }
}

/** At least 3 fresh readings and a distinct departure. Only a duration survives the run. */
internal class VisitWatch {
    private var start: Long? = null
    private var seen = 0L
    private var count = 0
    private var away = 0
    fun observe(time: Long, accuracy: Double, distance: Double): Long? {
        if (time<=seen) return null
        if (time-seen>60_000L || accuracy !in 0.0..30.0 || !distance.isFinite()) {
            start=null;count=0;away=0
        }
        seen=time
        if (accuracy !in 0.0..30.0 || !distance.isFinite()) return null
        if(distance+accuracy < 85) {
            if(start==null) start=time
            count++
            away=0
        } else if (distance-accuracy > 110) {
            val first=start ?: return null
            away++
            if (away>=2) {
                val duration=time-first
                val valid=count>=3 && duration in 60_000L..7_200_000L
                start=null;count=0;away=0
                return duration.takeIf { valid }
            }
        }
        return null
    }
}
