package cz.courierledger.portal

import java.time.LocalDate

/**
 * One accepted import, never the display summary. [through] is the inclusive report date,
 * not the scan date. Only this import's monetary readings can inherit [moneyConfirmed].
 */
internal data class PortalRecord(
    val through: LocalDate,
    val readings: Readings,
    val moneyConfirmed: Boolean
) {
    val capturedAt: Long = readings.values.maxOfOrNull { it.at } ?: 0L
}

/** Separate the last-seen display values (including undated legacy data) from dated evidence. */
internal data class PortalArchive(
    val display: Readings = emptyMap(),
    val records: List<PortalRecord> = emptyList()
) {
    fun append(input: PortalRecord): PortalArchive {
        require(input.readings.isNotEmpty())
        val record = input.copy(readings = input.readings.mapValues { (field, row) ->
            acceptedReading(field, row.value, row.at)
        })
        val latest = display.toMutableMap()
        record.readings.forEach { (field, row) ->
            if (row.at >= (latest[field]?.at ?: 0L)) latest[field] = row
        }

        // Reopening the same capture must not replay a superseded correction. Reading is a
        // Java object without value equality, so compare the persisted scalars explicitly.
        if (records.any { other ->
            other.capturedAt == record.capturedAt && other.sameValues(record) &&
                other.readings.all { (key, row) -> row.at == record.readings[key]?.at }
        }) return this

        // A rescan of the same counters updates their observation time without adding a copy.
        // Partial captures stay separate, even on the same day. Never carry unobserved values
        // to a new date or promote earlier monetary readings to confirmed month totals.
        val prior = records.indexOfFirst { it.through == record.through }
        val next = records.toMutableList()
        if (prior >= 0 && record.capturedAt >= next[prior].capturedAt && next[prior].sameValues(record)) {
            next.removeAt(prior)
        }
        next.add(0, record)
        next.sortByDescending { it.capturedAt }
        return PortalArchive(latest, next.take(LIMIT))
    }

    private fun PortalRecord.sameValues(other: PortalRecord): Boolean =
        through == other.through && moneyConfirmed == other.moneyConfirmed &&
            readings.size == other.readings.size &&
            readings.all { (key, row) -> row.value == other.readings[key]?.value }

    companion object {
        const val LIMIT = 1024

        fun acceptedReading(field: String, raw: String, at: Long): PortalReview.Reading {
            require(at > 0)
            val value = requireNotNull(PortalFields.valueOf(field, raw))
            return PortalReview.Reading(value, at, false)
        }
    }
}
