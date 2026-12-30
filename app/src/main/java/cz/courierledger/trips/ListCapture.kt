package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import kotlin.math.abs

/** Indices in slots, uncertain and hidden always refer to the unmodified camera frame. */
internal data class ListReading(
    val rows: List<Stop>,
    val slots: List<Int?>,
    val uncertain: Map<Int,Int?>,
    val hidden: Set<Int>
)

/**
 * Session state for the live, pre-departure list only. A gap in recognition is not
 * evidence of a scroll. Keep vertical positions of confirmed cards across gaps,
 * but never use a fuzzy match to write fields, reconcile money or merge orders.
 */
internal class ListCapture {
    private val votes = ScanVotes()
    private val names = RouteCheck.NameEvidence()
    private data class Band(val top: Double, val bottom: Double) {
        fun covers(other: Band): Boolean {
            val overlap = minOf(bottom,other.bottom) - maxOf(top,other.top)
            return abs(top - other.top) <= .045 ||
                overlap > .54 * minOf(bottom-top, other.bottom-other.top) && abs(top-other.top) < .095
        }
    }
    private data class Anchor(val row: Stop, val band: Band)
    private val anchors = ArrayList<Anchor>()

    // Full-frame OCR and a magnified crop can describe the very same block.
    // Two customers at one house are still two votes when their rows are separate.
    private fun overlaps(a: OcrLine, b: OcrLine, width: Int): Boolean {
        val dy = minOf(a.bottom,b.bottom) - maxOf(a.top,b.top)
        if (dy < minOf(a.height,b.height)*.72) return false
        val dx = minOf(a.right,b.right) - maxOf(a.left,b.left)
        return dx >= .44 * minOf(a.right-a.left,b.right-b.left).coerceAtLeast(1) ||
            abs(a.centerX-b.centerX) < width*.045
    }

    private fun quality(item: LocatedCard): Int {
        val c = item.card
        return (if (c.firstName.isNotBlank()) 4 else 0) + (if (c.lastName.isNotBlank()) 2 else 0) +
            (if (c.bags >= 0) 3 else 0) + (if (c.window.isNotBlank()) 1 else 0)
    }

    private fun physical(frame: List<LocatedCard>, width: Int): List<Int> {
        val kept = mutableListOf<Int>()
        for (i in frame.indices.sortedWith(compareByDescending<Int> { quality(frame[it]) }
                .thenByDescending { frame[it].box.confidence ?: 0f })) {
            if (kept.none { overlaps(frame[it].box, frame[i].box, width) ||
                    sameScan(frame[it].card,frame[i].card) }) kept += i
        }
        return kept.sortedBy { frame[it].box.top }
    }

    // Reject distant strings early. One or two edits cover clipped glyphs, a
    // transposition, and spaces introduced by perspective correction.
    private fun closeText(a: String, b: String): Boolean {
        if (a == b) return true
        val limit = if (minOf(a.length,b.length) >= 7) 2 else 1
        if (abs(a.length-b.length) > limit || minOf(a.length,b.length) < 3) return false
        val costs = IntArray(b.length+1) { it }
        for (i in a.indices) {
            var diagonal = costs[0]
            costs[0] = i+1
            var best = i+1
            for (j in b.indices) {
                val up = costs[j+1]
                costs[j+1] = minOf(up+1,costs[j]+1,diagonal + if (a[i] == b[j]) 0 else 1)
                best = minOf(best,costs[j+1])
                diagonal = up
            }
            if (best > limit) return false
        }
        return costs.last() <= limit
    }

    private fun clipped(a: String, b: String): Boolean {
        val short = if (a.length < b.length) a else b
        val full = if (a.length < b.length) b else a
        return short.length >= 5 && (full.startsWith(short) || full.endsWith(short))
    }

    private fun suspect(old: Stop, next: Stop, stationary: Boolean): Boolean {
        if (sameScan(old,next)) return false
        val identified = old.personKey.isNotEmpty() && next.personKey.isNotEmpty()
        if (RouteCheck.matches(old,next)) {
            // Let the normal reader fill incomplete rows and confirm genuinely
            // different people at one address. Do not vote a clipped name in twice.
            if (!identified || old.personKey == next.personKey) return false
            return !RouteCheck.distinctPeople(old,next) || stationary &&
                clipped(old.personKey,next.personKey)
        }
        if (!stationary && (!identified || old.personKey != next.personKey)) return false
        val street = old.streetKey
        val seen = next.streetKey
        val sameDigits = street.filter(Char::isDigit) == seen.filter(Char::isDigit)
        if (!stationary && !sameDigits) return false
        // A chain can use one account for several branches. Neither a shared
        // street number and bag count nor a shared street in two different
        // towns is evidence that the earlier card is still on the screen.
        if (street == seen && old.withoutPostal != old.key && next.withoutPostal != next.key &&
            !closeText(old.withoutPostal,next.withoutPostal)) return false
        val nearStreet = closeText(street,seen) || clipped(street,seen)
        val sameCustomer = identified && old.personKey == next.personKey && ' ' in next.personKey
        if (!nearStreet && !(stationary && (closeText(old.key,next.key) || clipped(old.key,next.key)))) return false
        val nearName = !identified || old.personKey == next.personKey ||
            !RouteCheck.distinctPeople(old,next) || clipped(old.personKey,next.personKey)
        if (!nearName) return false
        if (!sameDigits && !sameCustomer && old.bags >= 0 && next.bags >= 0 && old.bags != next.bags) return false
        if (stationary) return true
        // On a return visit, only a strong identity and close full address
        // count as a possible repeat. Never group different towns by street alone.
        return closeText(old.key,next.key) || closeText(old.withoutPostal,next.withoutPostal)
    }

    fun read(before: List<Stop>, frame: List<LocatedCard>, expected: Int, width: Int, height: Int): ListReading {
        val indices = physical(frame,width)
        val hidden = frame.indices.toSet() - indices.toSet()
        val h = height.coerceAtLeast(1).toDouble()
        val bands = frame.map { Band(it.box.top/h, it.box.bottom/h) }
        val visible = indices.map { frame[it].card }
        names.observeRestorations(before,visible)
        val known = RouteCheck.visibleSlots(before, visible, false)
        // Another confirmed card moving vertically is positive evidence of scrolling.
        // Horizontal motion and frames with no readable cards do not clear anchors.
        if (indices.indices.any { j ->
            val slot = known[j] ?: return@any false
            val prior = anchors.filter { it.row == before[slot] }
            prior.isNotEmpty() && prior.none { it.band.covers(bands[indices[j]]) }
        }) anchors.clear()

        val held = mutableMapOf<Int,Int?>()
        val present = known.filterNotNull().toSet()
        for ((pos, i) in indices.withIndex()) {
            if (known[pos] != null) continue
            val next = frame[i].card.stop()
            // If two actual rows are visible at once, one cannot be a
            // reacquisition of the other. Screen position alone is never an ID.
            val sameBand = anchors.filter { it.band.covers(bands[i]) }
            val candidates = before.indices.filter { slot ->
                if (slot in present) return@filter false
                val old = before[slot]
                !names.canRestoreName(old,next) && suspect(old, next, sameBand.any { it.row == old })
            }
            // Two identical saved orders can both fit a noisy reading. Hold it
            // without choosing a slot instead of manufacturing a third delivery.
            if (candidates.isNotEmpty()) held[i] = candidates.singleOrNull()
                ?: candidates.singleOrNull { slot -> sameBand.any { it.row == before[slot] } }
        }
        val usable = indices.filter { it !in held }
        val raw = usable.map { frame[it].card }
        names.observe(raw)
        val after = RouteCheck.extend(before,votes.cards(raw,false,existing=before),expected,names)
        val assigned = RouteCheck.visibleSlots(after, raw, false)
        val slots = MutableList<Int?>(frame.size) { null }
        usable.forEachIndexed { pos,i ->
            // A name can briefly leave the crop. Keep its saved number only on
            // the same band with a unique, exact address and a matching count.
            // This display fallback never votes, fills fields or assigns money.
            val id = assigned[pos]
            if (id == null) {
                val c = raw[pos]
                if (c.fullName.isNotBlank() || c.bags <= 0 ||
                    visible.count { it.key == c.key } != 1) return@forEachIndexed
                val next = c.stop()
                val slot = after.indices.singleOrNull { RouteCheck.matches(after[it],next) } ?: return@forEachIndexed
                val saved = after[slot]
                if (saved.key != c.key || saved.bags != c.bags || saved.fullName.isBlank() ||
                    slot in assigned || anchors.none { it.row == saved && it.band.covers(bands[i]) }) return@forEachIndexed
                slots[i] = slot
                return@forEachIndexed
            }
            slots[i] = id
            anchors.removeAll { it.band.covers(bands[i]) }
            anchors.add(Anchor(after[id],bands[i]))
        }
        while (anchors.size > 12) anchors.removeAt(0)
        // Inserting a missed order above the old one may have moved its number.
        val uncertain = held.mapValues { (_,slot) ->
            if (slot == null) return@mapValues null
            after.indexOfFirst { it === before[slot] }.takeIf { it >= 0 }
                ?: after.indexOf(before[slot]).takeIf { it >= 0 } ?: slot
        }
        // A later night frame can resolve the preview amount after the order
        // has been saved. Keep the saved spelling and all confirmed fields.
        if (frame.none { it.lowLight }) return ListReading(after,slots,uncertain,hidden)
        val completed = after.map { saved ->
            if (saved.suggestedTip != null || saved.tip != null || saved.cancelled ||
                saved.addressEdited || saved.cargo.isNotEmpty() || saved.bags <= 0 ||
                after.count { it.key == saved.key } != 1) return@map saved
            val index = frame.indices.singleOrNull { frame[it].card.key == saved.key }
                ?: return@map saved
            val seen = frame[index]
            val card = seen.card
            if (!seen.lowLight || card.bags != saved.bags || card.suggestedTip == null ||
                !before.any { it.key == saved.key && it.bags == saved.bags } ||
                saved.firstName.isBlank() || !saved.firstName.equals(card.firstName, ignoreCase = true) ||
                minOf(saved.lastName.length, card.lastName.length) < 5 ||
                !closeText(saved.lastName.lowercase(), card.lastName.lowercase())) return@map saved
            saved.copy(suggestedTip = card.suggestedTip)
        }
        return ListReading(completed,slots,uncertain,hidden)
    }
}
