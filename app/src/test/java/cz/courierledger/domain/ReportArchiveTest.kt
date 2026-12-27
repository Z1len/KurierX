package cz.courierledger.domain

import cz.courierledger.db.*
import org.junit.Assert.*
import org.junit.Test

class ReportArchiveTest {
    private val date = "2026-12-27"
    private val shift = ShiftEntity(11, date, 3, 10L, 3_600_010L, ShiftStatus.COMPLETE)
    private fun route(id: Long, owner: String? = "A") = RouteEntity(id, shift.id, date, RouteType.OT,
        Warehouse.LIBOC, confirmed = true, accountUid = owner, finishedAt = 208L)
    private fun history(vararg routes: RouteEntity) = buildHistory(
        listOf(shift), routes.map { RouteTotals(it, 1, 1, 0, 0) }, emptyList())
    private fun order(id: Long, tip: Long) = CustomerOrderRow(
        id, 100, date, RouteType.OT, Warehouse.LIBOC, id, "Test", "Person", "U Parku $id", 1, tip)

    @Test fun allTiesAppearEvenOnSameRouteWithoutDuplicatingRescans() {
        val orders = listOf(order(1, 25000), order(2, 25000), order(3, 25000), order(4, 800))
        assertEquals(listOf(1L, 2L, 3L), highestTips(orders + orders).map { it.orderId })
        assertTrue(highestTips(listOf(order(7, 0))).isEmpty())
        assertEquals(listOf(4L), highestTips(orders.map {
            if (it.orderId == 4L) it.copy(tipHellers = 31000L) else it
        }).map { it.orderId })
    }

    @Test fun archiveDoesNotDiscloseAnotherProfilesRows() {
        val sample = history(route(10), route(11, "B"), route(12, null),
            route(13).copy(confirmed = false), route(14).copy(deletedAt = 20))
        assertEquals(listOf(10L), confirmedForProfile(sample, "A", false).map { it.route.id })
        assertEquals(listOf(10L,12L), confirmedForProfile(sample, "A", true).map { it.route.id })
        assertTrue(confirmedForProfile(sample, null, false).isEmpty())
    }

    @Test fun returnAndFinancialClosureAreDifferentMoments() {
        val routes = history(route(1), route(2)).single().routes
        val rows = timeline(routes, 280L) {
            if (it == 1L) listOf(0L, 18L, 40L, 190L) else listOf(220L, null, 245L, null)
        }
        assertEquals(listOf(18L, 22L, 150L, 30L), rows.first().parts)
        assertEquals(220L, rows.first().parts.filterNotNull().sum())
        assertTrue(rows.last().parts.all { it == null })
    }

    @Test fun districtAnonymityAndRobustTiming() {
        assertFalse(mayShowDistrict(29, 6))
        assertFalse(mayShowDistrict(55, 4))
        assertTrue(mayShowDistrict(30, 5))
        assertNull(archiveMedian(emptyList()))
        assertEquals(7L, archiveMedian(listOf(65L, 7L, 3L)))
        assertEquals(8L, archiveMedian(listOf(65L, 7L, 3L, 9L)))
        assertEquals("Praha 6", archiveQuarter("U Parku 15, 160 00 Praha 6"))
        assertNull(archiveQuarter("U Parku 15"))
    }
}
