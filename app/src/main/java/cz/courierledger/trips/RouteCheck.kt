package cz.courierledger.trips

import cz.courierledger.addresses.AddressHints
import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

// OCR variously returns "s.r.o.", "s. r. o." or "sro". Only normalize the
// terminal legal form, keeping the business name and delivery address intact.
private val companySuffix = Regex("""\bs *r *o$""")
private fun customerKey(name: String) = AddressHints.canonical(name).replace(companySuffix, "sro")

/** The slot is a position on this run, never a customer or cargo identifier. */
data class Stop(
    val address: String,
    val bags: Int = 0,
    val tip: Long? = null,
    val cancelled: Boolean = false,
    val cargo: String = "",
    val firstName: String = "",
    val lastName: String = "", val window: String = "", val floor: String = "", val suggestedTip: Long? = null,
    val addressEdited: Boolean = false
) {
    val key = AddressHints.canonical(address)
    val fullName get() = "$firstName $lastName".trim()
    internal val personKey = customerKey(fullName)
    internal val streetKey = if (',' in address) AddressHints.canonical(address.substringBefore(',')) else key
    internal val withoutPostal = if (key.substringAfterLast(' ').let { it.length == 5 && it.all(Char::isDigit) })
        key.substringBeforeLast(' ') else key
}

data class Card(val address: String, val bags: Int, val tip: Long? = null, val timed: Boolean = false,
                val firstName: String = "", val lastName: String = "", val window: String = "", val floor: String = "", val suggestedTip: Long? = null,
                val completedMinute: Int? = null, val deliveryDate: String? = null) {
    val key = AddressHints.canonical(address)
    val fullName get() = "$firstName $lastName".trim()
    internal val personKey = customerKey(fullName)
    internal fun stop() = Stop(address, bags, firstName = firstName, lastName = lastName, window = window, floor = floor, suggestedTip = suggestedTip)
}

object RouteCheck {
    // A clipped final v and y read as j are common in this narrow cell.
    private const val LEFT = """z\s*[b6]\s*[yvij](?:\s*[vw](?:a(?:[jli][il]c[il](?:ch)?)?)?)?"""
    private const val RIGHT = """z[a4]k[ae4]ze[kx]"""
    private val label = Regex("""(?<![a-z])$LEFT[.,:·\s-]*$RIGHT(?![a-z])""")
    private val firstWord = Regex("""$LEFT[.,:·-]?""")
    private val secondWord = Regex("""$RIGHT[.:]?""")
    private val completed = Regex("""\bodje[t7][yvij]?ch\s*k[o0][l1i]\b""")
    private val warehouseLabel = Regex("""\bsklad\b""")
    private val temperatureLabel = Regex("""\btep[l1i]ota\b""")
    private val digits = Regex("""[.:–—=|,\s-]*([0-9ilo]{1,3})(?![a-z0-9]|[.,:]\d)""")
    private const val KM_NUMBER = """\d{1,4}(?:[ \t]*[.,][ \t]*\d{1,2})?"""
    private const val KM = """(?<![\da-z.,+/–−-])(?<!\d:)($KM_NUMBER)\s*km\b(?!\s*[/²])"""
    private const val ROUTE = """(?:tras[ay]|tr(?:as)?\.|vzd(?:al(?:enost)?)?\.?|km)"""
    private val routeLabel = Regex("""(?<![a-z])(?:$LEFT|zb\.)[.,:·\s-]*$ROUTE(?![a-z])""")
    private val routeWord = Regex("""$ROUTE[:.]?""")
    private val km = Regex(KM)
    private val kmNumber = Regex(KM_NUMBER)
    private val separator = Regex("""[\s:=|·•]*""")
    private val countAndKm = Regex("""([.:=|\s]*[0-9ilo]{1,3})[\s|·•]+$KM""")
    private fun plain(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "").replace('\u00a0',' ').replace('\u202f',' ')
    private fun count(value: String): Int? {
        val token = digits.find(value)?.takeIf { it.range.first == 0 }?.groupValues?.get(1) ?: return null
        return token.replace('i','1').replace('l','1').replace('o','0').toIntOrNull()?.takeIf { it in 1..999 }
    }

    private fun countCell(value: String): Int? = when {
        digits.matches(value) -> count(value)
        else -> countAndKm.matchEntire(value)?.let { count(it.groupValues[1]) }
    }

    fun expected(text: String): Int? {
        val input = plain(text)
        val hits = label.findAll(input).mapNotNull {
            val tail = input.substring(it.range.last + 1).trimStart().substringBefore('\n')
            countCell(tail.trimEnd())
        }.toList()
        if (hits.isNotEmpty()) return hits.distinct().singleOrNull()
        return input.lines().zipWithNext().mapNotNull { (above, below) ->
            if (label.matches(below.trim()) && digits.matches(above.trim())) count(above) else null
        }.distinct().singleOrNull()
    }

    // Estimate a substring's box only when ML Kit grouped several column labels
    // into a single line. Word boxes, when available, take priority.
    private fun part(box: OcrLine, text: String, match: MatchResult): OcrLine {
        val width = box.right - box.left
        return box.copy(left = box.left + width * match.range.first / text.length,
            right = box.left + width * (match.range.last + 1) / text.length)
    }

    private fun adjacent(left: OcrLine, right: OcrLine): Boolean {
        val h = maxOf(left.height,right.height)
        return right.left - left.right in -h/4..2*h && abs(right.centerY-left.centerY) <= h*.7
    }

    private fun distanceNumber(boxes: List<Pair<OcrLine,String>>, unit: OcrLine) =
        boxes.filter { (n,s) -> kmNumber.matches(s) && adjacent(n,unit) }.maxByOrNull { it.first.right }

    /** Never use the next OCR line as the count when coordinates are available.
     * ML Kit may list the number first and the adjacent column many lines later. */
    fun expected(frame: OcrText): Int? {
        if (frame.lines.isEmpty() && frame.elements.isEmpty()) return expected(frame.text)
        val boxes = frame.elements.ifEmpty { frame.lines }.map { it to plain(it.text.trim()) }
        // An integer immediately before the unit belongs to the distance,
        // even if ML Kit splits it into a separate word next to the count.
        val distances = boxes.filter { it.second == "km" }.mapNotNull { (unit,_) ->
            distanceNumber(boxes,unit)?.first
        }.toSet()
        val candidates = boxes.mapNotNull { (box,t) ->
            if (box in distances) return@mapNotNull null
            val n = countCell(t) ?: return@mapNotNull null
            val hit = digits.find(t) ?: return@mapNotNull null
            if (hit.value.none(Char::isDigit)) null else part(box,t,hit) to n
        }
        val lines = frame.lines.ifEmpty { frame.elements }.map { it to plain(it.text.trim()) }
        val values = mutableSetOf<Int>()
        val anchors = mutableListOf<OcrLine>()
        for ((box,t) in boxes) {
            if (!firstWord.matches(t)) continue
            for ((word,token) in boxes) {
                if (!secondWord.matches(token)) continue
                val height = maxOf(box.height,word.height)
                val dx = word.centerX - box.centerX
                if (dx <= 0 || word.left - box.right > 2 * height ||
                    abs(word.centerY - box.centerY) > height * .65 + dx * .25) continue
                anchors += box.copy(right = word.right, top = minOf(box.top,word.top),
                    bottom = maxOf(box.bottom,word.bottom))
            }
        }
        val lineAnchors = mutableListOf<OcrLine>()
        for ((box,t) in lines) {
            val hit = label.find(t) ?: continue
            val rest = t.substring(hit.range.last+1)
            val inline = countCell(rest)
            if (inline != null && rest.any(Char::isDigit)) values += inline
            else lineAnchors += part(box,t,hit)
        }
        for (box in anchors.ifEmpty { lineAnchors }) {
            val w = box.right - box.left
            // A rotated label has a tall bounding box. Cap its influence so
            // unrelated numbers lower down in the order list cannot match.
            for ((n,value) in candidates) {
                val h = maxOf(n.height.toDouble(),minOf(box.height.toDouble(),w * .25))
                val dy = n.centerY - box.centerY
                if (abs(n.centerX - box.centerX) <= w * .38 + h * .45 &&
                    dy >= h * .4 && dy <= h * 3.25) values += value
            }
        }
        if (values.isNotEmpty()) return values.singleOrNull()

        // Fallback for an illegible first caption. The warehouse/temperature
        // pair gives the distance and tilt between the first two columns.
        // Transfer that vector to the completed-runs cell and require both
        // numbers on the same baseline. No extrapolation from a lone number.
        fun headings(pattern: Regex) = lines.mapNotNull { (box,t) ->
            pattern.find(t)?.let { part(box,t,it) }
        }
        val laps = headings(completed).singleOrNull() ?: return null
        val temp = headings(temperatureLabel).singleOrNull() ?: return null
        // The last column also ends in «na sklad».
        val depot = headings(warehouseLabel).singleOrNull { it.centerX < temp.centerX } ?: return null
        val pitch = temp.centerX - depot.centerX
        val rise = temp.centerY - depot.centerY
        if (pitch < 3 * maxOf(depot.height,temp.height) || abs(rise) > pitch * .42 ||
            abs(laps.centerX-temp.centerX) > pitch * .40 ||
            (laps.centerY-temp.centerY).toDouble() !in pitch * .30..pitch * 1.65) return null
        val adjacent = boxes.mapNotNull { (n,t) ->
            if ((t.toIntOrNull() ?: -1) !in 0..999 || abs(n.centerX-laps.centerX) > pitch * .27 ||
                (n.centerY-laps.centerY).toDouble() !in pitch * .07..pitch * .49) null else n
        }.singleOrNull() ?: return null
        for ((n,value) in candidates) {
            if (abs(n.centerX - (adjacent.centerX - pitch)) <= pitch * .30 &&
                abs(n.centerY - (adjacent.centerY - rise)) <= pitch * .19 &&
                (n.centerY - (laps.centerY-rise)).toDouble() in pitch * .04..pitch * .57) values += value
        }
        return values.singleOrNull()
    }

    private fun kilometers(s: String) = s.filterNot(Char::isWhitespace).replace(',', '.')
        .toDoubleOrNull()?.takeIf { it in 0.0..5000.0 }

    /** Text-only OCR may list the value before the caption. Only use an adjacent
     * value, never the first kilometre amount somewhere on the screen. */
    fun remainingKm(text: String): Double? {
        val t = plain(text)
        val amounts = km.findAll(t).toList()
        val captions = routeLabel.findAll(t).toList()
        if (captions.isNotEmpty()) {
            if (amounts.zipWithNext().any { (a,b) ->
                separator.matches(t.substring(a.range.last + 1,b.range.first))
            }) return null
            return amounts.filter { amount ->
                captions.any { caption ->
                    if (amount.range.first > caption.range.last)
                        separator.matches(t.substring(caption.range.last + 1, amount.range.first))
                    else amount.range.last < caption.range.first &&
                        t.substring(0, amount.range.first).substringAfterLast('\n').isBlank() &&
                        separator.matches(t.substring(amount.range.last + 1, caption.range.first))
                }
            }.mapNotNull { kilometers(it.groupValues[1]) }.distinct().singleOrNull()
        }
        // Some versions place both values in the orders tile.
        if (amounts.size != 1) return null
        return label.findAll(t).mapNotNull {
            val pair = countAndKm.find(t.substring(it.range.last + 1)) ?: return@mapNotNull null
            if (pair.range.first == 0 && count(pair.groupValues[1]) != null)
                kilometers(pair.groupValues[2]) else null
        }.singleOrNull()
    }

    /** ML Kit returns dashboard columns in arbitrary order. Use the same cell
     * as the route heading, even when it wraps or the unit has its own box. */
    fun remainingKm(frame: OcrText): Double? {
        if (frame.lines.isEmpty() && frame.elements.isEmpty()) return remainingKm(frame.text)
        val lines = frame.lines.ifEmpty { frame.elements }.map { it to plain(it.text.trim()) }
        val words = frame.elements.ifEmpty { frame.lines }.map { it to plain(it.text.trim()) }
        val anchors = lines.flatMap { (box,t) -> routeLabel.findAll(t).map { part(box,t,it) } }.toMutableList()
        for ((box,t) in words) {
            if (!firstWord.matches(t)) continue
            for ((word,token) in words) {
                if (!routeWord.matches(token)) continue
                val h = maxOf(box.height,word.height)
                if (adjacent(box,word)) anchors += box.copy(right = word.right)
                else if (abs(box.centerX-word.centerX) <= (box.right-box.left)*.5 &&
                    word.centerY-box.centerY in 1..2*h) anchors += word
            }
        }
        val values = lines.flatMap { (box,t) ->
            km.findAll(t).mapNotNull { hit ->
                // A different caption on the same line wins over a nearby
                // route heading. Allow a merged temperature/distance row.
                val prefix = t.substring(0,hit.range.first).trimEnd(' ',':','=','|','·','•')
                if (prefix.lastOrNull()?.isLetter() == true && !prefix.endsWith("°c") &&
                    !prefix.endsWith("km") && routeLabel.findAll(prefix).lastOrNull()?.range?.last != prefix.lastIndex)
                    return@mapNotNull null
                kilometers(hit.groupValues[1])?.let { part(box,t,hit) to it }
            }
        }.toMutableList()
        // The number and km can end up in separate ML Kit lines.
        for ((unit,t) in lines) {
            if (t != "km") continue
            val number = distanceNumber(lines,unit) ?: continue
            kilometers(number.second)?.let { values += number.first.copy(right = unit.right) to it }
        }
        if (anchors.isNotEmpty()) {
            return values.filter { (value,_) ->
                anchors.any { heading ->
                    val h = maxOf(value.height,heading.height)
                    val w = heading.right-heading.left
                    val dy = value.centerY-heading.centerY
                    adjacent(heading,value) || dy >= .4*h && dy <= 3.25*h &&
                        abs(value.centerX-heading.centerX) <= w*.45 + h
                }
            }.map { it.second }.distinct().singleOrNull()
        }
        // Without its own caption the distance has to share the orders cell.
        val amount = values.singleOrNull() ?: return null
        val (orders,title) = lines.singleOrNull { label.containsMatchIn(it.second) } ?: return null
        if (km.containsMatchIn(title)) return remainingKm(title)
        val value = amount.first
        val text = plain(value.text.trim())
        if (!km.matches(text) && !kmNumber.matches(text) && !countAndKm.matches(text)) return null
        if (expected(title) != null && adjacent(orders,value)) return amount.second
        return amount.second.takeIf {
            lines.any { (box,t) ->
                val h = maxOf(orders.height,box.height)
                countCell(t) != null && box.centerY-orders.centerY in 1..3*h &&
                    abs(box.left-orders.centerX) <= (orders.right-orders.left)*.5 + h &&
                    (countAndKm.matches(t) && box.centerY == value.centerY || adjacent(box,value) ||
                        value.centerY-box.centerY in 1..2*h && abs(value.centerX-box.centerX) <= h)
            }
        }
    }

    /** The count and distance can become legible in different frames. A crop
     * is part of the original frame and must never count as a second vote. */
    internal class DashboardScan {
        private val votes = ScanVotes()
        private val distances = ArrayDeque<Double?>()
        private var previous: Int? = null
        private var countAt = 0L
        var orders: Int? = null
            private set
        var distance: Double? = null
            private set

        fun observe(count: Int?, km: Double?, now: Long) {
            if (count != null && previous != null && count != previous) {
                distances.clear()
                orders = null
                distance = null
            }
            if (count != null) previous = count
            votes.counter(count)?.let {
                if (orders != it) countAt = now
                orders = it
            }
            distances.addLast(km)
            if (distances.size > 4) distances.removeFirst()
            if (km != null) {
                distance = km.takeIf { distances.count { it == km } >= 2 &&
                    distances.none { it != null && it != km } }
            } else if (distance !in distances) distance = null
        }

        fun ready(now: Long) = orders != null && (distance != null || now - countAt >= 2500L)
    }

    fun warehouse(text: String): cz.courierledger.db.Warehouse? {
        val t = plain(text)
        if ("sklad" !in t) return null
        val names = mapOf("liboc" to cz.courierledger.db.Warehouse.LIBOC,
            "chrastany" to cz.courierledger.db.Warehouse.CHRASTANY,
            "pocernice" to cz.courierledger.db.Warehouse.HORNI_POCERNICE)
        return names.filter { (name,_) -> Regex("""\b$name\b""").containsMatchIn(t) }.values.singleOrNull()
    }

    fun repeats(stops: List<Stop>): Set<String> = stops.map { it.key }.filter { it.isNotBlank() }
        .groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    internal fun matches(a: Stop,b: Stop): Boolean {
        if (a.key == b.key) return true
        // A city or postcode may be clipped at an edge of the frame. Never
        // merge two different complete localities on the basis of street alone.
        return a.streetKey == b.key || b.streetKey == a.key || a.withoutPostal == b.key || b.withoutPostal == a.key
    }

    private fun nameKey(stop: Stop) = stop.personKey

    // One observation per actual frame, never per retry, inferred name or cropped card.
    // Keep this evidence only while the list camera is open.
    internal class NameEvidence {
        private val seen = mutableMapOf<Pair<String,String>, Int>()
        private var current = emptySet<Pair<String,String>>()
        private var preexisting: List<Stop>? = null
        private data class Restoration(val identity: ScanIdentity, val person: String, val minute: Int?)
        private val restorations = mutableMapOf<Restoration, Int>()
        private var currentRestorations = emptySet<Restoration>()

        fun begin(rows: List<Stop>) {
            if (preexisting == null) preexisting = rows.toList()
        }

        private fun restorationFields(prior: Stop, next: Stop): Boolean {
            val complete = next.scanIdentity() ?: return false
            val priorTip = prior.tip ?: prior.suggestedTip
            return prior.key == complete.address && prior.bags == complete.bags &&
                (priorTip == null || priorTip == complete.tip)
        }

        private fun restorable(prior: Stop, next: Stop): Boolean {
            if (!restorationFields(prior,next) || prior.addressEdited || prior.cancelled ||
                prior.cargo.isNotEmpty() || next.personKey.length <= prior.personKey.length ||
                preexisting.orEmpty().any { matches(it,prior) }) return false
            val words = next.personKey.split(' ')
            if (words.count { it.length >= 2 } < 2) return false
            // A single visible surname is initially stored in firstName.
            // Restore the entire pair, never append the same surname to itself.
            return prior.personKey.length >= 2 && prior.personKey in words ||
                next.personKey.replace("rn","m") == prior.personKey.replace("rn","m")
        }

        // A held rn/m variant may supply evidence, but only two independent
        // complete raw fingerprints may release it. Do not mix bag/tip variants
        // or count multiple crops of one frame as additional observations.
        fun observeRestorations(rows: List<Stop>, cards: List<Card>, history: Boolean = false) {
            begin(rows)
            currentRestorations = cards.mapNotNull { card ->
                val next = if (history) card.stop().copy(tip = card.tip) else card.stop()
                val prior = rows.singleOrNull {
                    restorationFields(it,next) && (!history ||
                        it.tip != null && it.completionMinute() == card.completedMinute)
                } ?: return@mapNotNull null
                if (!restorable(prior,next)) return@mapNotNull null
                Restoration(next.scanIdentity()!!, next.personKey, if (history) card.completedMinute else null)
            }.toSet()
            currentRestorations.forEach { id ->
                restorations[id] = 1 + (restorations[id] ?: 0).coerceAtMost(1)
            }
        }

        fun canRestoreName(prior: Stop, next: Stop, minute: Int? = null): Boolean {
            if (!restorable(prior,next)) return false
            val id = Restoration(next.scanIdentity()!!, next.personKey, minute)
            return id in currentRestorations && restorations[id] == 2
        }

        fun observe(cards: List<Card>) {
            current = cards.map { it.key to it.personKey }.toSet()
            current.forEach { id ->
                if (id.first.isNotBlank() && id.second.split(' ').count { it.length >= 2 } >= 2)
                    seen[id] = 1 + (seen[id] ?: 0).coerceAtMost(1)
            }
        }

        fun confirmed(stop: Stop) = seen[stop.key to nameKey(stop)] == 2
        fun visible(stop: Stop) = (stop.key to nameKey(stop)) in current
    }

    // One misspelling, a transposition or a clipped surname is not another order.
    internal fun distinctPeople(a: Stop, b: Stop): Boolean {
        val x = nameKey(a)
        val y = nameKey(b)
        if (x == y || x.contains(y) || y.contains(x) ||
            x.split(' ').sorted() == y.split(' ').sorted()) return false
        val costs = IntArray(y.length + 1) { it }
        for (i in x.indices) {
            var diagonal = costs[0]
            costs[0] = i + 1
            for (j in y.indices) {
                val up = costs[j+1]
                costs[j+1] = minOf(up + 1, costs[j] + 1, diagonal + if (x[i] == y[j]) 0 else 1)
                diagonal = up
            }
        }
        return costs.last() > maxOf(2, maxOf(x.length,y.length)/5)
    }

    private fun canFill(a: Stop, b: Stop): Boolean {
        if (!matches(a,b)) return false
        if (sameScan(a,b)) return true
        if (a.fullName.isNotBlank() && b.fullName.isNotBlank() && nameKey(a) != nameKey(b)) return false
        if (a.suggestedTip != null && b.suggestedTip != null && a.suggestedTip != b.suggestedTip) return false
        return a.bags < 0 || b.bags < 0 || a.bags == b.bags
    }

    private fun fill(a: Stop, b: Stop): Stop = a.copy(
        firstName = if (a.fullName.isBlank()) b.firstName else a.firstName,
        lastName = if (a.fullName.isBlank()) b.lastName else a.lastName,
        bags = if (a.bags == UNKNOWN_BAGS) b.bags else a.bags,
        window = a.window.ifBlank { b.window }, floor = a.floor.ifBlank { b.floor },
        suggestedTip = a.suggestedTip ?: b.suggestedTip
    )

    fun extend(old: List<Stop>, frame: List<Card>, expected: Int): List<Stop> =
        extend(old, frame, expected, null)

    /** Combine only observations of the same customer. Separate scans at one
     * house require two independent sightings of each distinctly different name. */
    internal fun extend(old: List<Stop>, frame: List<Card>, expected: Int, names: NameEvidence?): List<Stop> {
        names?.begin(old)
        val incoming = frame.filter { it.key.isNotBlank() }.map { it.stop() }
        if (incoming.isEmpty() || old.size > expected) return old
        val result = old.toMutableList()
        var cursor = 0
        incoming.forEachIndexed { index, next ->
            // Check the whole capture, including rows above the scroll cursor.
            // A repeated recipient spelling must never manufacture another slot.
            val duplicate = result.indices.singleOrNull { sameScan(result[it],next) }
            if (duplicate != null) {
                val prior = result[duplicate]
                val filled = fill(prior, next)
                // rn often collapses to m in the first blurred view. A later
                // independent pair may restore it on the same complete capture
                // fingerprint. Never rewrite a preloaded/manual recipient or
                // accept an arbitrary longer name from another customer.
                result[duplicate] = if (names?.canRestoreName(prior,next) == true) filled.copy(
                    firstName = next.firstName, lastName = next.lastName) else filled
                cursor = maxOf(cursor,duplicate + 1)
                return@forEachIndexed
            }
            // The first accepted spelling may have lacked a preview tip.
            // Restore only the unique row confirmed by raw complete readings;
            // a fuzzy name alone still cannot donate fields or add a new order.
            val restoration = result.indices.singleOrNull { names?.canRestoreName(result[it],next) == true }
            if (restoration != null) {
                result[restoration] = fill(result[restoration],next).copy(
                    firstName = next.firstName, lastName = next.lastName)
                cursor = maxOf(cursor,restoration + 1)
                return@forEachIndexed
            }
            val same = result.indices.filter { matches(result[it],next) }
            val candidates = same.filter { canFill(result[it], next) }
            val resolved = if (candidates.size <= 1) candidates else {
                val exact = candidates.filter { next.fullName.isNotBlank() && nameKey(result[it]) == nameKey(next) }
                exact.ifEmpty { candidates }
            }
            // Do not guess which delivery to enrich if a clipped frame fits multiple slots.
            val remaining = resolved.filter { it >= cursor }
            val existing = remaining.firstOrNull()
            if (existing != null) {
                if (resolved.size > 1 && incoming.count { canFill(it,next) } < resolved.size) return@forEachIndexed
                val prior = result[existing]
                // A clipped card may have inherited the previous viewer's name
                // from the voting window. Never transfer its fields to that viewer.
                if (names != null && prior.fullName.isNotBlank() &&
                    (next.fullName.isBlank() || !names.visible(next))) {
                    // A current anonymous reading can still complete numeric
                    // fields on one exact saved address. It must not donate
                    // text from another card or overwrite a known/manual value.
                    if (next.fullName.isBlank() && names.visible(next) && same.size == 1 &&
                        prior.key == next.key && next.bags >= 0 &&
                        !prior.addressEdited && !prior.cancelled && prior.cargo.isEmpty()) {
                        result[existing] = prior.copy(
                            bags = if (prior.bags == UNKNOWN_BAGS) next.bags else prior.bags,
                            suggestedTip = prior.suggestedTip ?: next.suggestedTip)
                        cursor = existing + 1
                    }
                    return@forEachIndexed
                }
                val filled = fill(prior, next)
                // A manual correction wins over an apparently more complete OCR reading.
                result[existing] = if (!prior.addressEdited && same.size == 1 && prior.key.length < next.key.length &&
                    (prior.key == next.streetKey || prior.key == next.withoutPostal))
                    filled.copy(address = next.address) else filled
                cursor = existing + 1
            } else {
                if (result.size >= expected) return@forEachIndexed
                val visibleTogether = incoming.count { matches(it,next) } > same.size
                val separate = same.isNotEmpty() && names != null && names.visible(next) && names.confirmed(next) && same.all { i ->
                    val prior = result[i]
                    prior.key == next.key && names.confirmed(prior) && distinctPeople(prior,next)
                }
                if (!visibleTogether && !separate) return@forEachIndexed
                val following = incoming.drop(index+1).firstNotNullOfOrNull { future ->
                    (cursor until result.size).firstOrNull { canFill(result[it],future) }
                }
                val at = following ?: if (cursor > 0) cursor else result.size
                result.add(at, next)
                cursor = at + 1
            }
        }
        return result
    }

    private fun historySlot(stops: List<Stop>, next: Stop): Int? {
        val strict = stops.indices.filter { canFill(stops[it],next) }
        val slot = if (strict.size == 1) strict.single() else {
            if (strict.isNotEmpty() || next.bags < 0) return null
            // On a unique, complete address a stable bag count identifies the
            // planned slot even when OCR flickers in the name. Never use the
            // amount to select between two planned deliveries.
            val address = stops.indices.filter { matches(stops[it],next) }
            address.singleOrNull()?.takeIf {
                stops[it].key == next.key && stops[it].bags == next.bags
            } ?: return null
        }
        val row = stops[slot]
        // A street clipped before the town needs a second matching field.
        return slot.takeIf { row.key == next.key ||
            row.personKey.isNotEmpty() && row.personKey == next.personKey ||
            row.bags > 0 && row.bags == next.bags }
    }

    // History may be in a different order. Resolve identity before checking
    // amounts, so an already saved zero cannot break a tie between customers.
    internal fun visibleSlots(stops: List<Stop>, cards: List<Card>, history: Boolean): List<Int?> {
        val shown = cards.map { it.stop() }
        val used = mutableSetOf<Int>()
        return shown.mapIndexed { i, next ->
            if (history) {
                val slot = historySlot(stops,next) ?: return@mapIndexed null
                val row = stops[slot]
                return@mapIndexed slot.takeIf {
                    !row.cancelled && row.tip != null && row.tip == cards[i].tip && used.add(slot)
                }
            }
            val matches = stops.indices.filter { sameScan(stops[it], next) ||
                canFill(stops[it], next) && nameKey(stops[it]) == nameKey(next) }
            val simultaneous = shown.count { it.key == next.key && nameKey(it) == nameKey(next) && it.bags == next.bags }
            val slot = when {
                matches.size == 1 -> matches.first()
                matches.size == simultaneous && matches.all { stops[it].key == next.key && stops[it].bags == next.bags } ->
                    matches.firstOrNull { it !in used }
                else -> null
            }
            slot?.takeIf { used.add(it) }
        }
    }

    internal fun addressSeen(stops: List<Stop>, card: Card): Boolean {
        val next = card.stop()
        return stops.any { matches(it,next) }
    }

    private fun earlierAddress(row: Stop, candidate: Stop, earlier: Set<String>): Boolean {
        if (earlier.isEmpty()) return false
        val full = if (row.key.length > candidate.key.length) row else candidate
        if (row.key in earlier || candidate.key in earlier ||
            full.streetKey in earlier || full.withoutPostal in earlier) return true
        // Earlier keys have lost their commas. A town or postcode may be
        // missing from both current readings. A second house number (12/3)
        // is not a town and must not be discarded as a suffix of house 12.
        if (full.key != full.withoutPostal) return false
        val prefix = full.key + " "
        return earlier.any { key ->
            if (!key.startsWith(prefix)) return@any false
            val suffix = key.substring(prefix.length)
            suffix.length == 5 && suffix.all(Char::isDigit) ||
                full.streetKey == full.key && suffix.firstOrNull()?.isLetter() == true
        }
    }

    /** Never assign a tip twice or infer a zero from an unreadable amount. */
    fun reconcile(stops: List<Stop>, cards: List<Card>, earlier: Set<String> = emptySet()): List<Stop> {
        val result = stops.toMutableList()
        val proposals = mutableMapOf<Int, MutableList<Card>>()
        for (c in cards) {
            val tip = c.tip ?: continue
            if (tip < 0 || c.key.isBlank()) continue
            val candidate = c.stop()
            val index = historySlot(stops,candidate) ?: continue
            if (!c.timed && earlierAddress(stops[index],candidate,earlier)) continue
            proposals.getOrPut(index) { mutableListOf() }.add(c)
        }
        for ((i, readings) in proposals) {
            val stop = stops[i]
            if (stop.cancelled || readings.map { it.tip }.distinct().size > 1 ||
                stop.tip != null && stop.tip != readings.first().tip) continue
            // A partial plan entry can individually fit two different people
            // or towns. The same amount (especially zero) is no corroboration.
            val observations = readings.map { it.stop() }
            if (readings.any { one -> readings.any { other ->
                !canFill(one.stop(),other.stop()) && !(sameScan(one,other) && stop.key == one.key)
            } }) continue
            val named = observations.firstOrNull { it.fullName.isNotBlank() } ?: observations.first()
            val observation = named.copy(bags = observations.firstOrNull { it.bags >= 0 }?.bags ?: UNKNOWN_BAGS)
            result[i] = fill(stop, observation).copy(tip = stop.tip ?: readings.first().tip)
        }
        return result
    }


    private val cargoLabel = Regex("""(?i)\b(?:cargo|kargo)(?:\s*(?:id|číslo|č\.))?[\s:#-]*([a-z0-9][a-z0-9-]{2,35})\b""")
    fun readCargo(text: String): String? = cargoLabel.findAll(text)
        .map { cargoKey(it.groupValues[1]) }.filter { id -> id.any { it.isDigit() } }
        .distinct().singleOrNull()

    fun cargoKey(s: String) = s.uppercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '-' }

    fun checkCargo(stops: List<Stop>, previous: Set<String> = emptySet()) {
        val entries = stops.filter { it.cargo.isNotBlank() }.map { cargoKey(it.cargo) }
        require(entries.none { it.isBlank() }) { "Исправь номер карго" }
        require(entries.distinct().size == entries.size) { "Номер карго повторяется. Проверь карточки в истории." }
        require(entries.none { it in previous }) { "Этот карго уже был в закрытой трассе за день. Проверь карточки." }
    }

    // Exclusions are explicit. Repeated addresses never reduce the paid count.
    fun delivered(stops: List<Stop>): List<Stop> = stops.filterNot { it.cancelled }

    fun validate(stops: List<Stop>, expected: Int, closing: Boolean) {
        require(expected in 1..999 && stops.size == expected) { "В списке ${stops.size} из $expected. Проверь пропуски и повторы." }
        require(stops.all { it.key.isNotBlank() && it.bags in UNKNOWN_BAGS..999 }) { "Проверь адреса и пакеты" }
        checkCargo(stops)
        if (closing) {
            require(stops.all { it.cancelled || it.tip != null && it.tip in 0..99_999_999L }) {
                "Сверь все заказы. Для доставки без чаевых укажи 0."
            }
            require(stops.any { !it.cancelled }) { "Нет выполненных заказов. Можно отменить весь черновик." }
        }
    }
}
