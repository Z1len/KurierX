package cz.courierledger.domain

import cz.courierledger.db.CalendarEntryEntity
import cz.courierledger.db.DataSource
import cz.courierledger.db.Warehouse
import org.junit.Assert.*
import org.junit.Test

class PortalCalendarImportTest {
    private val owner = "test-courier"
    private val morning = CalendarEntryEntity(date = "2027-01-03", plannedStartMinutes = 360,
        plannedRings = 4, warehouse = Warehouse.CHRASTANY)
    private val evening = morning.copy(plannedStartMinutes = 1020, plannedRings = 2)

    @Test fun overlapsAreIdempotentAndUnseenDaysSurvive() {
        val manual = morning.copy(id = 11, accountUid = owner, source = DataSource.USER_CORRECTION)
        val otherDay = morning.copy(id = 12, date = "2027-01-10", accountUid = owner)
        val old = listOf(manual, otherDay)
        val input = listOf(evening.copy(id = 42, importRequestId = "test-request"), morning, evening)
        val added = portalCalendarAdditions(owner, input, old)
        assertEquals(listOf(evening.copy(accountUid = owner, source = DataSource.IMPORT)), added)
        assertTrue(portalCalendarAdditions(owner, input, old + added).isEmpty())
        assertEquals(listOf(manual, otherDay), old)
    }

    @Test fun conflictingBlocksAreRejectedBeforeAnyWrite() {
        for (different in listOf(morning.copy(warehouse = Warehouse.LIBOC), morning.copy(plannedRings = 3))) {
            assertThrows(IllegalArgumentException::class.java) {
                portalCalendarAdditions(owner, listOf(evening, different), listOf(morning))
            }
            assertThrows(IllegalArgumentException::class.java) {
                portalCalendarAdditions(owner, listOf(evening, morning, different), emptyList())
            }
        }
    }

    @Test fun rejectsForeignAndInvalidData() {
        val foreign = morning.copy(accountUid = "another-courier")
        for (invalid in listOf(foreign, morning.copy(deletedAt = 100L), morning.copy(date = "2027-02-29"),
            morning.copy(plannedRings = 0), morning.copy(plannedRings = 21),
            morning.copy(plannedStartMinutes = -1), morning.copy(plannedStartMinutes = 1440))) {
            assertThrows(IllegalArgumentException::class.java) {
                portalCalendarAdditions(owner, listOf(evening, invalid), emptyList())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            portalCalendarAdditions(owner, listOf(morning), listOf(foreign))
        }
        assertThrows(IllegalArgumentException::class.java) {
            portalCalendarAdditions(" ", listOf(morning), emptyList())
        }
    }

    @Test fun sameStartOnDifferentDatesIsValidAndDeletedRowsDoNotBlockImports() {
        val next = morning.copy(date = "2027-02-03")
        val old = listOf(morning.copy(deletedAt = 10L), evening.copy(accountUid = "another-courier"))
        val added = portalCalendarAdditions(owner, listOf(next, morning), old)
        assertEquals(listOf(morning.date, next.date), added.map { it.date })
        assertTrue(added.all { it.accountUid == owner && it.importRequestId == null })
    }
}
