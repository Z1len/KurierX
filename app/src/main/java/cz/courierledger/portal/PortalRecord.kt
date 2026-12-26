package cz.courierledger.portal

import java.time.LocalDate

/**
 * One accepted import, never the display summary. [through] is the inclusive report date,
 * not the scan date. Only this import's monetary readings can inherit [moneyConfirmed].
 */
internal data class PortalRecord(
    val through: LocalDate,
    val readings: Readings,
    val moneyConfirmed: Boolean,
    // Preserve the first sighting of identical counters across same-day rescans.
    val firstCaptureAt: Long = readings.values.maxOfOrNull { it.at } ?: 0L
) {
    val capturedAt: Long = readings.values.maxOfOrNull { it.at } ?: 0L
}

/** Separate the last-seen display values (including undated legacy data) from dated evidence. */
internal data class PortalArchive(
    val display: Readings = emptyMap(),
    val records: List<PortalRecord> = emptyList()
) {
    /** A later scan on the same reporting day only updates the starting point. */
    fun startsTracking(through: LocalDate, selected: Set<String>, moneyConfirmed: Boolean): Boolean {
        val counters = selected.filter { key ->
            key == "orders_month" || (key == "orders_total" && "orders_month" !in selected) ||
                (moneyConfirmed && key in setOf("earnings", "tips", "bonuses", "penalties"))
        }
        return counters.isNotEmpty() && records.none { record ->
            record.through < through && counters.any { key ->
                key in record.readings && (key == "orders_total" ||
                    (record.through >= through.withDayOfMonth(1) && (key == "orders_month" || record.moneyConfirmed)))
            }
        }
    }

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

        val next = records.toMutableList()
        next.add(0, record)
        next.sortByDescending { it.capturedAt }

        // Compare whole captures in observation order, even for delayed saves.
        // Unrelated partial scans do not interrupt a run of identical readings.
        // A correction of any shared field does: 214 → 215 → 214 is real history.
        var newest = -1
        val kept = ArrayList<PortalRecord>(next.size)
        for (candidate in next) {
            if (candidate.through != record.through) {
                kept.add(candidate)
                continue
            }
            if (candidate.sameValues(record)) {
                val later = kept.getOrNull(newest)
                if (later != null && candidate.readings.all { (field, row) ->
                    row.at <= later.readings.getValue(field).at
                }) {
                    if (candidate.firstCaptureAt < later.firstCaptureAt) {
                        kept[newest] = later.copy(firstCaptureAt = candidate.firstCaptureAt)
                    }
                    continue
                }
                newest = kept.size
            } else if (candidate.readings.any { (field, row) ->
                val inputRow = record.readings[field] ?: return@any false
                candidate.moneyConfirmed != record.moneyConfirmed || row.value != inputRow.value
            }) {
                newest = -1
            }
            kept.add(candidate)
        }
        if (kept == records) return this
        return PortalArchive(latest, kept.take(LIMIT))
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
