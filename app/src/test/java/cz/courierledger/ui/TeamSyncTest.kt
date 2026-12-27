package cz.courierledger.ui
import cz.courierledger.db.*
import org.junit.Assert.*
import org.junit.Test
import java.time.YearMonth

class TeamSyncTest {
    private val request=PlanRequest("new",YearMonth.of(2026,12))
    private val block=CalendarEntryEntity(date="2026-12-11",plannedStartMinutes=420,plannedRings=3,
        source=DataSource.IMPORT,accountUid="current",importRequestId="new")
    private val route=RouteEntity(id=5,shiftId=1,routeDate=block.date,routeType=RouteType.OT,
        warehouse=Warehouse.LIBOC,confirmed=true,accountUid="current")
    @Test fun onlySuccessfulImportForSameRequestAndAccountCanCompleteIt(){
        fun completed(b:CalendarEntryEntity) = ShareBatch(emptyList(),emptyList(),listOf(b),request).completedBy("current")
        assertEquals(request,completed(block))
        assertNull(completed(block.copy(accountUid="other")))
        assertNull(completed(block.copy(date="2027-01-02")))
        assertNull(completed(block.copy(importRequestId="revoked")))
        assertNull(completed(block.copy(source=DataSource.MANUAL)))
    }
    @Test fun customerDetailsNeverEnterSharedDocuments(){
        val row=SharedDelivery(OrderEntity(routeId=5,customerId=17,rawAddress="PRIVATE ADDRESS",normalizedAddress="private",packages=6,tipHellers=900,cargo="PRIVATE CARGO",latitude=50.1,longitude=14.2),"PRIVATE FIRST","PRIVATE LAST")
        val fields=ShareBatch(listOf(route),listOf(row),emptyList(),null).documents("current").getValue("rings/5")
        assertEquals(1,fields["orderCount"]);assertEquals(6,fields["packages"]);assertEquals(900L,fields["tipHellers"])
        assertEquals(emptyList<Any>(),fields["orders"]);assertFalse(fields.toString().contains("PRIVATE"));assertFalse(fields.containsKey("lat"))
    }
    @Test fun oldRecordsOtherAccountsAndUnconfirmedRingsStayLocal(){
        val batch=ShareBatch(listOf(route,route.copy(id=6,accountUid=null),route.copy(id=8,confirmed=false),
            route.copy(id=7,accountUid="other")),emptyList(),listOf(block.copy(accountUid=null),block),request)
        val docs=batch.documents("current")
        assertEquals(setOf("rings/5","months/2026-12"),docs.keys)
        assertEquals(1,(docs.getValue("months/2026-12").getValue("blocks") as List<*>).size)
        assertTrue(batch.documents("unknown").isEmpty())
    }
}
