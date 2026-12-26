package cz.courierledger.ui

import cz.courierledger.addresses.AddressHints
import cz.courierledger.trips.Card
import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.RouteCheck
import cz.courierledger.trips.Stop
import kotlin.math.abs

/**
 * Camera-session state. Keep route positions in acceptance order. A screen read,
 * a better spelling or a second view of a saved stop is not a new acceptance.
 */
internal class RecentConfirmations {
    private val slots = ArrayDeque<Int>()

    private fun append(index: Int) {
        if (index in slots) return
        slots.addLast(index)
        if (slots.size > 4) slots.removeFirst()
    }

    private fun entries(rows: List<Stop>) = slots.map { IndexedValue(it, rows[it]) }

    fun list(before: List<Stop>, after: List<Stop>): List<IndexedValue<Stop>> {
        if (after.size > before.size) {
            // extend() can insert above a previously seen stop, but preserves
            // existing order and all known fields. Equal stops are distinct slots.
            val moved = IntArray(before.size)
            val added = mutableListOf<Int>()
            var old = 0
            for ((i, row) in after.withIndex()) {
                val prior = before.getOrNull(old)
                if (prior != null && (prior === row || (
                    RouteCheck.matches(prior, row) &&
                    (prior.fullName.isBlank() || prior.personKey == row.personKey) &&
                    (prior.bags < 0 || prior.bags == row.bags)
                ))) {
                    moved[old++] = i
                } else added += i
            }
            if (old == before.size) {
                for (i in slots.indices) slots[i] = moved[slots[i]]
                added.forEach(::append)
            } else slots.clear() // Never attach a stale number to another person.
        }
        return entries(after)
    }

    fun history(
        before: List<Stop>, after: List<Stop>, voted: List<Card>, earlier: Set<String> = emptySet()
    ): List<IndexedValue<Stop>> {
        val changed = after.indices.filter { i ->
            before[i].tip == null && after[i].tip != null && !after[i].cancelled
        }
        // Reconciliation returns route order, but history is normally scanned
        // backwards. Use only confirmed transitions, in the voted frame's order.
        if (changed.size <= 1) changed.forEach(::append)
        else {
            // Only a multi-confirmation frame needs ordering. Resolve each
            // vote using the same pure matcher and *original* rows. A rejected
            // partial name must not reorder two people at the same address.
            val remaining = changed.toMutableSet()
            for (vote in voted) {
                val single = RouteCheck.reconcile(before, listOf(vote), earlier)
                val i = remaining.singleOrNull { single[it].tip == after[it].tip } ?: continue
                append(i)
                remaining.remove(i)
                if (remaining.isEmpty()) break
            }
        }
        return entries(after)
    }
}

private val houseNumber = Regex("""(?:^|\s)(\d{1,5}\p{L}?(?:\s*/\s*\d{1,5}\p{L}?)?)(?=\s|$)""")

// Keep the number in a separate text cell so even a long street cannot push it out.
internal fun scannerStreet(address: String): Pair<String, String> {
    val first = address.substringBefore(',').trim()
    val house = houseNumber.findAll(first).firstOrNull {
        first.substring(0, it.range.first).any(Char::isLetter)
    } ?: return first to ""
    return first.substring(0, house.range.first).trim() to house.groupValues[1].replace(" ", "")
}

internal data class ScanBox(
    val left: Float, val top: Float, val right: Float, val bottom: Float, val accepted: Boolean
)

internal data class BoxFrame(val boxes: List<ScanBox> = emptyList(), val expiresAt: Long? = null)

/**
 * Display only. Nothing here votes on a card or changes the route. Geometry
 * may suppress a stale outline, but can never confer a check mark.
 */
internal class ScannerTracker {
    private companion object {
        const val SETTLE_MS = 420L
        const val MISSED_FRAME_MS = 340L
        const val STALLED_CAMERA_MS = 950L
    }

    private data class Identity(val address: String, val person: String, val tip: Long?)
    private data class Track(
        val key: Identity, val box: ScanBox, val seen: Long, val expires: Long,
        val amberUntil: Long, val moving: Boolean
    )

    private var tracks = emptyList<Track>()
    private var width = 0
    private var height = 0

    fun clear(): BoxFrame {
        tracks = emptyList()
        return BoxFrame()
    }

    fun expire(now: Long): BoxFrame {
        tracks = tracks.filter { it.expires > now }
        return BoxFrame(tracks.map { it.box }, tracks.minOfOrNull { it.expires })
    }

    private fun dy(a: ScanBox, b: ScanBox) = abs((a.top + a.bottom) - (b.top + b.bottom)) / (2 * height)
    private fun dx(a: ScanBox, b: ScanBox) = abs((a.left + a.right) - (b.left + b.right)) / (2 * width)

    private fun smooth(old: ScanBox, next: ScanBox): ScanBox {
        fun edge(a: Float, b: Float, size: Int) = when {
            abs(b - a) <= size * .0025f -> a
            else -> a + (b - a) * .32f
        }
        return ScanBox(edge(old.left, next.left, width), edge(old.top, next.top, height),
            edge(old.right, next.right, width), edge(old.bottom, next.bottom, height), next.accepted)
    }

    fun update(
        cards: List<LocatedCard>, confirmed: Map<Int, Stop>, hidden: Set<Int>,
        width: Int, height: Int, now: Long
    ): BoxFrame {
        if (width != this.width || height != this.height) clear()
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        val old = tracks.filter { it.expires > now }.toMutableList()
        val current = mutableListOf<Track>()
        for ((i, item) in cards.withIndex()) {
            if (i in hidden) continue
            val saved = confirmed[i]
            val key = if (saved != null) Identity(saved.key, saved.personKey, saved.tip)
                else Identity(item.card.key, AddressHints.canonical(item.card.fullName), item.card.tip)
            val raw = with(item.box) {
                ScanBox(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), saved != null)
            }
            val prior = old.filter { it.key == key }.minByOrNull { dy(it.box, raw) + dx(it.box, raw) }
            if (prior != null) old.remove(prior)
            val moving = prior != null && (dy(prior.box, raw) > .035f || dx(prior.box, raw) > .055f)
            // Withdraw a disputed check immediately. Repeated alternating OCR
            // readings must settle before the same area can turn green again.
            val overlapping = if (prior == null) old.filter {
                dy(it.box, raw) < .05f && dx(it.box, raw) < .12f
            } else emptyList()
            val amberUntil = when {
                overlapping.isNotEmpty() || !raw.accepted && prior?.box?.accepted == true -> now + SETTLE_MS
                !raw.accepted && prior != null && prior.amberUntil > now -> now + SETTLE_MS
                else -> prior?.amberUntil ?: 0L
            }
            val nearby = overlapping.singleOrNull()?.box
            val box = when {
                prior != null && !moving -> smooth(prior.box, raw)
                // A flickering name can still describe a stationary region.
                // Smooth geometry only. The disputed region always stays amber.
                nearby != null && dy(nearby, raw) < .018f && dx(nearby, raw) < .03f -> smooth(nearby, raw)
                else -> raw
            }
            current += Track(key, box.copy(accepted = raw.accepted && now >= amberUntil),
                now, now + STALLED_CAMERA_MS, amberUntil, moving)
        }
        // Bridge a short unreadable frame only while stationary. New identities,
        // a scroll or a replacement in the same band invalidate the old box.
        val stationary = current.none { it.moving || it.amberUntil > now } &&
            old.none { it.moving } && current.all { item -> tracks.any { it.key == item.key } }
        if (stationary) {
            for (missing in old) {
                if (current.any { it.box.top < missing.box.bottom && it.box.bottom > missing.box.top }) continue
                current += missing.copy(expires = missing.seen + MISSED_FRAME_MS)
            }
        }
        tracks = current
        return expire(now)
    }
}
