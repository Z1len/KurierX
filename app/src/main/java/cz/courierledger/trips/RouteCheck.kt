package cz.courierledger.trips

import cz.courierledger.addresses.AddressHints
import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** The slot is a position on this run, never a customer or cargo identifier. */
data class Stop(
    val address: String,
    val bags: Int = 0,
    val tip: Long? = null,
    val cancelled: Boolean = false,
    val cargo: String = "",
    val firstName: String = "",
    val lastName: String = "", val window: String = "", val floor: String = "", val suggestedTip: Long? = null
) {
    val key = AddressHints.canonical(address)
    val fullName get() = "$firstName $lastName".trim()
    internal val personKey = AddressHints.canonical(fullName)
    internal val streetKey = if (',' in address) AddressHints.canonical(address.substringBefore(',')) else key
    internal val withoutPostal = if (key.substringAfterLast(' ').let { it.length == 5 && it.all(Char::isDigit) })
        key.substringBeforeLast(' ') else key
}

data class Card(val address: String, val bags: Int, val tip: Long? = null, val timed: Boolean = false,
                val firstName: String = "", val lastName: String = "", val window: String = "", val floor: String = "", val suggestedTip: Long? = null) {
    val key = AddressHints.canonical(address)
    val fullName get() = "$firstName $lastName".trim()
    internal fun stop() = Stop(address, bags, firstName = firstName, lastName = lastName, window = window, floor = floor, suggestedTip = suggestedTip)
}

object RouteCheck {
    // A clipped final v and y read as j are common in this narrow cell.
    private const val LEFT = """z\s*[b6]\s*[yvij](?:\s*[vw](?:a|ajicich)?)?"""
    private const val RIGHT = """z[a4]k[ae4]ze[kx]"""
    private val label = Regex("""(?<![a-z])$LEFT[.,:·\s-]*$RIGHT(?![a-z])""")
    private val firstWord = Regex("""$LEFT[.,:·-]?""")
    private val secondWord = Regex("""$RIGHT[.:]?""")
    private val completed = Regex("""\bodje[t7][yvij]?ch\s*k[o0][l1i]\b""")
    private val warehouseLabel = Regex("""\bsklad\b""")
    private val temperatureLabel = Regex("""\btep[l1i]ota\b""")
    private val digits = Regex("""[.:–—=|,\s-]*([0-9ilo]{1,3})(?![a-z0-9]|[.,:]\d)""")
    private fun plain(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "").replace('\u00a0',' ')
    private fun count(value: String): Int? {
        val token = digits.find(value)?.takeIf { it.range.first == 0 }?.groupValues?.get(1) ?: return null
        return token.replace('i','1').replace('l','1').replace('o','0').toIntOrNull()?.takeIf { it in 1..999 }
    }

    fun expected(text: String): Int? {
        val input = plain(text)
        val hits = label.findAll(input).mapNotNull {
            val tail = input.substring(it.range.last + 1).trimStart().substringBefore('\n')
            if (digits.matches(tail.trimEnd())) count(tail) else null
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

    /** Never use the next OCR line as the count when coordinates are available.
     * ML Kit may list the number first and the adjacent column many lines later. */
    fun expected(frame: OcrText): Int? {
        if (frame.lines.isEmpty() && frame.elements.isEmpty()) return expected(frame.text)
        val boxes = frame.elements.ifEmpty { frame.lines }.map { it to plain(it.text.trim()) }
        val candidates = boxes.mapNotNull { (box,t) ->
            if (!digits.matches(t) || t.none(Char::isDigit)) null else count(t)?.let { box to it }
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
            if (digits.matches(rest) && rest.any(Char::isDigit)) count(rest)?.let { values += it }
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

    fun remainingKm(text: String): Int? {
        val t = plain(text)
        if (!Regex("""zb[yj]va[jli][il]c[il]|zb[yvj]v[.]?\s*trasa""").containsMatchIn(t)) return null
        return Regex("""(?<![\d.,])(\d{1,4})\s*km\b""").findAll(t)
            .map { it.groupValues[1].toInt() }.distinct().singleOrNull()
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

        fun observe(cards: List<Card>) {
            current = cards.map { it.key to AddressHints.canonical(it.fullName) }.toSet()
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
        if (a.fullName.isNotBlank() && b.fullName.isNotBlank() && nameKey(a) != nameKey(b)) return false
        return a.bags < 0 || b.bags < 0 || a.bags == b.bags
    }

    private fun fill(a: Stop, b: Stop): Stop = a.copy(
        firstName = a.firstName.ifBlank { b.firstName },
        lastName = a.lastName.ifBlank { b.lastName },
        bags = if (a.bags == UNKNOWN_BAGS) b.bags else a.bags,
        window = a.window.ifBlank { b.window }, floor = a.floor.ifBlank { b.floor },
        suggestedTip = a.suggestedTip ?: b.suggestedTip
    )

    fun extend(old: List<Stop>, frame: List<Card>, expected: Int): List<Stop> =
        extend(old, frame, expected, null)

    /** Combine only observations of the same customer. Separate scans at one
     * house require two independent sightings of each distinctly different name. */
    internal fun extend(old: List<Stop>, frame: List<Card>, expected: Int, names: NameEvidence?): List<Stop> {
        val incoming = frame.filter { it.key.isNotBlank() }.map { it.stop() }
        if (incoming.isEmpty() || old.size > expected) return old
        val result = old.toMutableList()
        var cursor = 0
        incoming.forEachIndexed { index, next ->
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
                    (next.fullName.isBlank() || !names.visible(next))) return@forEachIndexed
                val filled = fill(prior, next)
                // Only enrich the pre-departure list. A live draft keeps its original
                // address key through history reconciliation and finalisation.
                result[existing] = if (same.size == 1 && prior.key.length < next.key.length &&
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

    // The overlay must refer to the same customer as the saved row. For two
    // identical deliveries require both cards on-screen to assign by position.
    internal fun visibleSlots(stops: List<Stop>, cards: List<Card>, history: Boolean): List<Int?> {
        val shown = cards.map { it.stop() }
        val used = mutableSetOf<Int>()
        return shown.mapIndexed { i, next ->
            val matches = stops.indices.filter { j ->
                val row = stops[j]
                canFill(row, next) && nameKey(row) == nameKey(next) &&
                    (!history || !row.cancelled && row.tip != null && row.tip == cards[i].tip)
            }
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

    /** Never assign a tip twice or infer a zero from an unreadable amount. */
    fun reconcile(stops: List<Stop>, cards: List<Card>, earlier: Set<String> = emptySet()): List<Stop> {
        val result = stops.toMutableList()
        val proposals = mutableMapOf<Int, MutableList<Card>>()
        for (c in cards) {
            val tip = c.tip ?: continue
            if (tip < 0 || c.key.isBlank() || (!c.timed && c.key in earlier)) continue
            val candidate = c.stop()
            val possible = stops.indices.filter { i ->
                val s = stops[i]
                matches(s, candidate) && (c.bags == UNKNOWN_BAGS || s.bags == UNKNOWN_BAGS || s.bags == c.bags) &&
                    (c.fullName.isBlank() || s.fullName.isBlank() || AddressHints.canonical(c.fullName) == AddressHints.canonical(s.fullName))
            }
            val index = possible.singleOrNull() ?: continue
            if (!c.timed && stops[index].key in earlier) continue
            proposals.getOrPut(index) { mutableListOf() }.add(c)
        }
        for ((i, readings) in proposals) {
            val stop = stops[i]
            if (stop.cancelled || readings.map { it.tip }.distinct().size > 1 ||
                stop.tip != null && stop.tip != readings.first().tip) continue
            val known = readings.map { it.bags }.filter { it >= 0 }.distinct()
            if (known.size > 1) continue
            val observation = readings.first().stop().copy(bags = known.singleOrNull() ?: UNKNOWN_BAGS)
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
