package cz.courierledger.addresses

import cz.courierledger.fuel.Geo
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

internal enum class Flag(val label: String, val caution: Boolean = false) {
    NO_LIFT("🚫 Нет лифта", true), LIFT("🛗 Есть лифт"),
    FLATS("🏢 Многоквартирный"), HOUSE("🏡 Частный дом"),
    PARKING("🅿️ Проблемы с парковкой", true), WALK("🚶 Далеко пешком", true);

    val opposite: Flag? get() = when (this) {
        NO_LIFT -> LIFT
        LIFT -> NO_LIFT
        FLATS -> HOUSE
        HOUSE -> FLATS
        else -> null
    }
}

internal enum class PinKind(val label: String) { ENTRANCE("🚪 Вход"), PARKING("🅿️ Парковка") }

internal data class AddressPin(
    val kind: PinKind, val point: Geo, val mine: Boolean = true, val shared: Boolean = false,
    val id: String = java.util.UUID.randomUUID().toString()
)

internal data class Mark(
    val address: String, val tags: Set<Flag> = emptySet(), val note: String = "",
    val pins: List<AddressPin> = emptyList(), val published: Set<Flag> = emptySet()
) {
    val empty: Boolean get() = tags.isEmpty() && note.isBlank() && pins.isEmpty() && published.isEmpty()
}

internal data class RouteHint(
    val point: Geo? = null, val tags: Set<Flag> = emptySet(), val note: String = "",
    val loading: Boolean = false, val pins: List<AddressPin> = emptyList(),
    val source: String? = null, val unavailable: Boolean = false, val mapsAllowed: Boolean = false
) {
    val difficult: Boolean get() = tags.any { it.caution }
}

internal object AddressHints {
    // Preserve house-number order (12/3 and 3/12 are different) and locality.
    fun canonical(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "")
        .replace(Regex("""\b(\d{3})\s+(\d{2})\b"""), "$1$2")
        .replace(Regex("""[^a-z0-9]+"""), " ").trim()

    fun id(text: String): String = digest("kurierx.hints.v1|" + canonical(text))

    fun account(uid: String?): String = digest(if (uid == null) "local" else "uid|$uid")

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    fun toggle(tags: Set<Flag>, tag: Flag): Set<Flag> =
        if (tag in tags) tags - tag else tags.filterNot { it == tag.opposite }.toSet() + tag

    fun decode(raw: List<*>): Set<Flag> {
        val known = raw.filterIsInstance<String>().toSet()
        return Flag.entries.filter { it.name in known }.toSet()
    }

    // Do not infer elevators or number of floors from a house number.
    fun inText(address: String): Flag? {
        val s = " " + canonical(address) + " "
        val house = " rodinny dum " in s || " rodinny domek " in s
        val flats = " bytovy dum " in s || " panelak " in s || " panelovy dum " in s
        return when {
            house && !flats -> Flag.HOUSE
            flats && !house -> Flag.FLATS
            else -> null
        }
    }

    fun mergeTags(personal: Set<Flag>, mine: Set<Flag>, others: Set<Flag>, suggested: Flag?): Set<Flag> {
        val tags = linkedSetOf<Flag>()
        for (group in listOf(personal, mine, others, setOfNotNull(suggested))) {
            for (tag in group) {
                val opposite = tag.opposite
                if (opposite == null || (opposite !in tags && opposite !in group)) tags.add(tag)
            }
        }
        return tags
    }

    // Czech addresses often store the street number separately from the descriptive number.
    // Always match a complete pair when present; never match 123/4 to 123 alone.
    fun matches(address: String, tags: Map<String, String>): Boolean {
        val street = canonical(tags["addr:street"] ?: tags["addr:place"].orEmpty())
        val raw = tags["addr:housenumber"].orEmpty()
        val number = canonical(raw)
        if (street.isBlank() || number.isBlank()) return false
        val normalized = canonical(address)
        val options = listOf(number, canonical(tags["addr:streetnumber"] ?: raw.substringAfter('/', "")))
            .filter { it.isNotBlank() }
        return options.any {
            val prefix = "$street $it"
            normalized == prefix || (normalized.startsWith("$prefix ") &&
                normalized.removePrefix("$prefix ").substringBefore(' ').let { n -> n.length >= 5 || n.firstOrNull()?.isDigit() != true })
        }
    }

    fun kind(tags: Map<String, String>): Flag? = when (tags["building"]) {
        "house", "detached", "semidetached_house", "bungalow" -> Flag.HOUSE
        "apartments" -> Flag.FLATS
        else -> when (tags["building:use"]) {
            "apartments" -> Flag.FLATS
            "house", "detached" -> Flag.HOUSE
            else -> null
        }
    }

    fun building(address: String, tags: Map<String, String>): Flag? =
        if (matches(address, tags)) kind(tags) else null
}
