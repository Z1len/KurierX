package cz.courierledger.addresses

/** The server result has no private fields. Never use a local note, flag or pin to populate it. */
internal data class MovedPublication(val flags: List<String>, val pins: List<AddressPin>)

internal object AddressCorrection {
    // Keep older labels still valid in Firestore even when this version no longer displays them.
    // The existing building's explicit answer wins for incompatible labels such as LIFT/NO_LIFT.
    fun publishedFlags(destination: List<String>, incoming: List<String>): List<String> {
        val result = destination.toMutableSet()
        for (name in incoming) {
            val opposite = Flag.entries.firstOrNull { it.name == name }?.opposite?.name
            if (opposite == null || opposite !in result) result.add(name)
        }
        return result.toList()
    }

    fun sharedPinIds(local: Mark, fetched: List<AddressPin>): Set<String> =
        (local.pins + fetched).filter { it.mine && it.shared }.map { it.id }.toSet()

    fun merge(address: String, destination: Mark, incoming: Mark, publication: MovedPublication?): Mark {
        val note = listOf(destination.note, incoming.note).filter { it.isNotBlank() }
            .distinct().joinToString("\n")
        val published = publication?.let { AddressHints.decode(it.flags) } ?: destination.published
        val personal = incoming.pins.filter { it.mine && !it.shared }
        val moved = publication?.pins.orEmpty().filter { it.mine && it.shared }
        // Navigation prefers the last saved private entrance. Keep the existing choice first.
        val existing = destination.pins.filter { it.mine }
        val extra = (personal + moved).filterNot { pin -> existing.any { it.id == pin.id } }
        return Mark(address, AddressHints.mergeTags(destination.tags, incoming.tags, emptySet(), null),
            note, (extra + existing).distinctBy { it.id }, published)
    }
}
