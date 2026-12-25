package cz.courierledger.addresses

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

internal enum class Flag(val label: String, val caution: Boolean = true) {
    HARD("Сложный адрес"), WALK("Далеко пешком"),
    NO_LIFT("Нет лифта"), LIFT("Есть лифт", false),
    FLOOR("Высокий этаж"), STAIRS("Лестница"),
    PARKING("Нет парковки"), ENTRANCE("Сложный вход"),
    FLATS("Многоквартирный", false), HOUSE("Частный дом", false);

    val opposite: Flag? get() = when (this) {
        NO_LIFT -> LIFT
        LIFT -> NO_LIFT
        FLATS -> HOUSE
        HOUSE -> FLATS
        else -> null
    }
}

internal data class Mark(val address: String, val tags: Set<Flag> = emptySet(), val note: String = "") {
    val empty: Boolean get() = tags.isEmpty() && note.isBlank()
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

    /** Nearby buildings alone are insufficient. Match the street and a full numbered address. */
    fun building(address: String, tags: Map<String, String>): Flag? {
        val street = canonical(tags["addr:street"].orEmpty())
        val number = canonical(tags["addr:housenumber"].orEmpty())
        if (street.isBlank() || number.isBlank()) return null
        val normalized = canonical(address)
        val match = "$street $number"
        if (normalized != match && !normalized.startsWith("$match ")) return null
        // A partial number should not match a longer Czech paired number.
        if (normalized.startsWith("$match ") && normalized.removePrefix("$match ").substringBefore(' ').let {
                it.length < 5 && it.firstOrNull()?.isDigit() == true
            }) return null
        return when (tags["building"]) {
            "house", "detached", "semidetached_house", "bungalow" -> Flag.HOUSE
            "apartments" -> Flag.FLATS
            else -> null
        }
    }
}
