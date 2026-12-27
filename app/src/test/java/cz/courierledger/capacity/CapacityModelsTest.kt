package cz.courierledger.capacity
import org.junit.Test
import org.junit.Assert.*
import java.time.*
class CapacityModelsTest {
 @Test fun contactsAndFormatting(){assertEquals("+420720420111",czechPhone("+420 720 420 111"));assertNull(czechPhone("+421720420111"));assertNull(czechPhone("72042011"));assertNull(czechPhone("7204201112"));assertEquals("720 420 111",phoneView("720420111"));assertNull(contactEmail("a@b"));assertEquals("a@b.cz",contactEmail("a@b.cz"))}
 @Test fun czechCutoff(){val m=YearMonth.of(2027,1);assertTrue(initialPlanning(m,Instant.parse("2026-12-20T22:59:59Z")));assertFalse(initialPlanning(m,Instant.parse("2026-12-20T23:00:00Z")))}
 @Test fun malformedAssignmentsCannotReplaceLocalCalendar(){val row=mapOf("date" to "2027-01-02","start" to 390,"rings" to 3,"warehouse" to "LIBOC");assertEquals(3,CapacityBlock.list(listOf(row),"2027-01").single().rings);assertTrue(runCatching{CapacityBlock.list(listOf(row,row),"2027-01")}.isFailure);assertTrue(runCatching{CapacityBlock.list(listOf(row+mapOf("start" to 390.5)),"2027-01")}.isFailure);assertTrue(runCatching{CapacityBlock.list(listOf(row),"2027-02")}.isFailure)}
}
