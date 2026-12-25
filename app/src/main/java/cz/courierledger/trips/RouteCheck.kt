package cz.courierledger.trips

import cz.courierledger.addresses.AddressHints
import java.text.Normalizer
import java.util.Locale

/** The slot is a position on this run, never a customer or cargo identifier. */
data class Stop(
    val address: String,
    val bags: Int = 0,
    val tip: Long? = null,
    val cancelled: Boolean = false,
    val cargo: String = ""
) {
    val key get() = AddressHints.canonical(address)
}

data class Card(val address: String, val bags: Int, val tip: Long? = null, val timed: Boolean = false) {
    val key get() = AddressHints.canonical(address)
}

object RouteCheck {
    private val counter = Regex("""(?<![a-z])zbyv(?:a|ajicich)?\.?\s*zakazek[\s:–—-]*(\d{1,3})(?![a-z0-9]|[.,:]\d)""")
    fun expected(text: String): Int? {
        val plain = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
        // Reject multiple contradictory readings, ramp numbers, timestamps and daily totals.
        return counter.findAll(plain).map { it.groupValues[1].toInt() }.distinct().singleOrNull()?.takeIf { it > 0 }
    }

    fun repeats(stops: List<Stop>): Set<String> = stops.map { it.key }.filter { it.isNotBlank() }
        .groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    /** Stitch the overlapping edges, preserving two identical cards visible simultaneously.
     * With no overlap we refuse to guess when a previously seen card returns. */
    fun extend(old: List<Stop>, frame: List<Card>, expected: Int): List<Stop> {
        val incoming = frame.filter { it.key.isNotBlank() }.map { Stop(it.address, it.bags) }
        if (incoming.isEmpty() || old.size >= expected) return old
        fun same(a: Stop,b: Stop) = a.key == b.key && a.bags == b.bags
        val overlap = (minOf(old.size, incoming.size) downTo 1).firstOrNull { n ->
            (0 until n).all { same(old[old.size - n + it], incoming[it]) }
        } ?: 0
        if (overlap == 0 && incoming.any { b -> old.any { same(it,b) } }) return old
        val tail = incoming.drop(overlap)
        if (old.size + tail.size > expected) return old
        return old + tail
    }

    /** Never assign the same reading to another order on the next frame.
     * A unique bag count can disambiguate two stops at the same address. */
    fun reconcile(stops: List<Stop>, cards: List<Card>, earlier: Set<String> = emptySet()): List<Stop> {
        val result = stops.toMutableList()
        for (c in cards) {
            val tip = c.tip ?: continue
            if (tip < 0 || c.key.isBlank() || (!c.timed && c.key in earlier)) continue
            if (cards.any { other -> other.key == c.key && other.tip != null && other.tip != tip &&
                    (other.bags == 0 || c.bags == 0 || other.bags == c.bags) }) continue
            val index = stops.indices.singleOrNull { i ->
                stops[i].key == c.key && (c.bags == 0 || stops[i].bags == 0 || stops[i].bags == c.bags)
            } ?: continue
            if (result[index].tip == null && !result[index].cancelled) {
                result[index] = result[index].copy(tip = tip)
            }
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
