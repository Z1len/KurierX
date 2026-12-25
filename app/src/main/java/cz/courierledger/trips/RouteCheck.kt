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
    private val label = Regex("""(?<![a-z])z\s*[b6]\s*[yvij]\s*[vw](?:a|ajicich)?[.,:·\s-]*z[a4]k[ae4]ze[kx](?![a-z])""")
    private val digits = Regex("""[.:–—=|,\s-]*([0-9ilo]{1,3})(?![a-z0-9]|[.,:]\d)""")
    private fun plain(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "").replace('\u00a0',' ')
    private fun count(value: String): Int? {
        val token = digits.find(value)?.takeIf { it.range.first == 0 }?.groupValues?.get(1) ?: return null
        return token.replace('i','1').replace('l','1').replace('o','0').toIntOrNull()?.takeIf { it in 1..999 }
    }

    fun expected(text: String): Int? {
        val input = plain(text)
        val hits = label.findAll(input).mapNotNull { count(input.substring(it.range.last + 1)) }.toList()
        if (hits.isNotEmpty()) return hits.distinct().singleOrNull()
        return input.lines().zipWithNext().mapNotNull { (above, below) ->
            if (label.matches(below.trim()) && digits.matches(above.trim())) count(above) else null
        }.distinct().singleOrNull()
    }

    /** In the four-column dashboard the number of completed runs is one cell
     * to the right of the number of stops. Match words to the cell, even when
     * the text engine merged all four labels into one long line. */
    fun expected(frame: OcrText): Int? {
        if (frame.lines.isEmpty()) return expected(frame.text)
        val boxes = frame.elements.ifEmpty { frame.lines }
        val candidates = boxes.mapNotNull { b ->
            val t = plain(b.text.trim())
            if (!digits.matches(t)) null else count(t)?.let { b to it }
        }
        val values = mutableSetOf<Int>()
        var seen = false
        fun probe(row: OcrLine, merged: Boolean) {
            seen = true
            val radius = (row.right - row.left) / 2 + row.height / 3
            val vertical = candidates.filter { (b,_) ->
                abs(b.centerX - row.centerX) <= radius && b.centerY > row.centerY &&
                    b.centerY - row.centerY <= maxOf(b.height,row.height) * 2.8
            }
            if (vertical.isNotEmpty()) {
                values.addAll(vertical.map { it.second })
                return
            }
            if (merged) return
            // Some screens place the value beside or above the label.
            val adjacent = candidates.filter { (b,_) ->
                abs(b.centerY - row.centerY) <= maxOf(row.height,b.height)*.68 && b.left >= row.right-row.height ||
                    b.centerY < row.centerY && abs(b.centerX - row.centerX) <= radius &&
                    row.centerY - b.centerY < maxOf(b.height,row.height)*2.1
            }
            values.addAll(adjacent.map { it.second })
        }
        val words = boxes.sortedBy { it.left }
        val firstWord = Regex("""^z[b6][yvij][vw](?:a|ajicich)?[.,:·-]?$""")
        val secondWord = Regex("""^z[a4]k[ae4]ze[kx][.:]?$""")
        for (row in words) {
            if (!firstWord.matches(plain(row.text.trim()))) continue
            val second = words.firstOrNull {
                secondWord.matches(plain(it.text.trim())) && it.left >= row.left &&
                    it.left - row.right <= row.height * 2 && abs(it.centerY-row.centerY) <= row.height
            } ?: continue
            probe(row.copy(right = second.right, bottom = maxOf(row.bottom,second.bottom)), false)
        }
        for (row in frame.lines) {
            val text = plain(row.text)
            val match = label.find(text) ?: continue
            seen = true
            val tail = text.substring(match.range.last + 1)
            val direct = count(tail)
            if (direct != null) values.add(direct)
            else if (!tail.any(Char::isLetterOrDigit)) probe(row,false)
            else if (frame.elements.isEmpty() && match.range.first < 3) {
                // Approximate only the left cell when an engine supplies no word boxes.
                val width = (row.right-row.left)*match.value.length / text.length
                probe(row.copy(right = row.left + width),true)
            }
        }
        if (seen) return values.singleOrNull()
        return expected(frame.lines.sortedWith(compareBy({ it.top }, { it.left })).joinToString("\n") { it.text })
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

    private fun matches(a: Stop,b: Stop): Boolean {
        if (a.key == b.key) return true
        // A city or postcode may be clipped at an edge of the frame. Never
        // merge two different complete localities on the basis of street alone.
        return a.streetKey == b.key || b.streetKey == a.key || a.withoutPostal == b.key || b.withoutPostal == a.key
    }

    private fun score(a: Stop, b: Stop): Int {
        if (!matches(a,b)) return 0
        val hasNames = a.fullName.isNotBlank() && b.fullName.isNotBlank()
        return 1 + (if (a.key == b.key) 2 else 0) +
            (if (hasNames && AddressHints.canonical(a.fullName) == AddressHints.canonical(b.fullName)) 8 else 0) +
            (if (a.bags > 0 && a.bags == b.bags) 4 else 0)
    }

    private fun fill(a: Stop, b: Stop): Stop = a.copy(
        firstName = a.firstName.ifBlank { b.firstName },
        lastName = a.lastName.ifBlank { b.lastName },
        bags = if (a.bags == 0) b.bags else a.bags,
        window = a.window.ifBlank { b.window }, floor = a.floor.ifBlank { b.floor },
        suggestedTip = a.suggestedTip ?: b.suggestedTip
    )

    /** Merge overlaps in either direction. A noisy count or name cannot invent a
     * second order; duplicates are accepted when actually seen together. */
    fun extend(old: List<Stop>, frame: List<Card>, expected: Int): List<Stop> {
        val incoming = frame.filter { it.key.isNotBlank() }.map { it.stop() }
        if (incoming.isEmpty() || old.size > expected) return old
        val result = old.toMutableList()
        var cursor = 0
        incoming.forEachIndexed { index, next ->
            val candidates = (cursor until result.size).filter { matches(result[it],next) }
            val existing = candidates.maxByOrNull { i ->
                val available = (i until result.size).count { matches(result[it], next) }
                val needed = (index until incoming.size).count { matches(incoming[it], next) }
                score(result[i], next) + if (available >= needed) 20 else 0
            }
            if (existing != null) {
                result[existing] = fill(result[existing],next)
                cursor = existing + 1
            } else {
                val occurrence = (0..index).count { matches(incoming[it],next) }
                if (occurrence <= result.count { matches(it,next) }) return@forEachIndexed
                if (result.size >= expected) return@forEachIndexed
                val following = incoming.drop(index+1).firstNotNullOfOrNull { future ->
                    (cursor until result.size).firstOrNull { matches(result[it],future) }
                }
                val at = following ?: if (cursor > 0) cursor else result.size
                result.add(at, next)
                cursor = at + 1
            }
        }
        return result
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
                matches(s, candidate) && (c.bags == 0 || s.bags == 0 || s.bags == c.bags) &&
                    (c.fullName.isBlank() || s.fullName.isBlank() || AddressHints.canonical(c.fullName) == AddressHints.canonical(s.fullName))
            }
            val index = possible.singleOrNull() ?: continue
            if (!c.timed && stops[index].key in earlier) continue
            proposals.getOrPut(index) { mutableListOf() }.add(c)
        }
        for ((i, readings) in proposals) {
            val stop = stops[i]
            if (stop.cancelled || stop.tip != null || readings.map { it.tip }.distinct().size > 1) continue
            result[i] = fill(stop, readings.first().stop()).copy(tip = readings.first().tip)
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
        require(stops.all { it.key.isNotBlank() && it.bags in 0..999 }) { "Проверь адреса и пакеты" }
        checkCargo(stops)
        if (closing) {
            require(stops.all { it.cancelled || it.tip != null && it.tip in 0..99_999_999L }) {
                "Сверь все заказы. Для доставки без чаевых укажи 0."
            }
            require(stops.any { !it.cancelled }) { "Нет выполненных заказов. Можно отменить весь черновик." }
        }
    }
}
