package cz.courierledger.domain

import cz.courierledger.db.CalendarEntryEntity
import cz.courierledger.db.DataSource
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Validate the entire reviewed batch before performing the first insert. */
internal fun portalCalendarAdditions(
    owner: String, reviewed: List<CalendarEntryEntity>, existing: List<CalendarEntryEntity>
): List<CalendarEntryEntity> {
    require(owner.isNotBlank()) { "Не удалось определить аккаунт." }
    val occupied = existing.filter { it.deletedAt == null }.groupBy { it.date to it.plannedStartMinutes }
    val additions = linkedMapOf<Pair<String, Int>, CalendarEntryEntity>()
    for (block in reviewed) {
        require(block.accountUid == null || block.accountUid == owner) { "Блок относится к другому аккаунту." }
        require(block.deletedAt == null) { "Удалённый блок нельзя импортировать." }
        val date = try {
            LocalDate.parse(block.date)
        } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("Проверьте дату блока.")
        }
        require(date.toString() == block.date) { "Проверьте дату блока." }
        val start = block.plannedStartMinutes
        require(start in 0 until 24 * 60) { "Проверьте время блока за $date." }
        require(block.plannedRings in 1..20) { "Проверьте количество колечек за $date." }
        val key = block.date to start
        val previous = occupied[key] ?: listOfNotNull(additions[key])
        if (previous.isNotEmpty()) {
            require(previous.all { it.accountUid.isNullOrBlank() || it.accountUid == owner }) {
                "В это время уже есть блок другого аккаунта. Проверьте график за $date."
            }
            require(previous.all { it.warehouse == block.warehouse && it.plannedRings == block.plannedRings }) {
                val time = "%02d:%02d".format(start / 60, start % 60)
                "За $date в $time найдены разные блоки. Проверьте склад и колечки. График не изменён."
            }
            continue
        }
        // A partial import must not satisfy a request for the entire month's schedule.
        additions[key] = block.copy(id = 0, source = DataSource.IMPORT, accountUid = owner, importRequestId = null)
    }
    return additions.values.sortedWith(compareBy<CalendarEntryEntity> { it.date }.thenBy { it.plannedStartMinutes })
}
