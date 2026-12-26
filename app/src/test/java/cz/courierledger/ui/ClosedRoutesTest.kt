package cz.courierledger.ui

import cz.courierledger.db.RouteEntity
import cz.courierledger.db.RouteType
import cz.courierledger.db.Warehouse
import cz.courierledger.domain.EarningsCalculator
import org.junit.Assert.*
import org.junit.Test

class ClosedRoutesTest {
    private val regular = RouteEntity(1L, 7L, "2026-12-26", RouteType.OT, Warehouse.LIBOC,
        confirmed = true, finishedAt = 101L)
    private val region = regular.copy(id = 2L, routeType = RouteType.REGION, finishedAt = 202L)
    private fun summary(route: RouteEntity) = RouteUiSummary(route, 3, 3, 0, 100, 15000, 0, 15100)

    @Test fun onlyConfirmedRoutesOfVisibleShiftInFinishOrder() {
        val all = listOf(region, regular.copy(id = 3L, shiftId = 2L), regular.copy(id = 4L, deletedAt = 21L),
            regular.copy(id = 5L, confirmed = false), regular.copy(id = 6L, finishedAt = null), regular).map(::summary)
        assertTrue(closedInShift(null, all).isEmpty())
        val visible = closedInShift(7L, all)
        assertEquals(listOf(regular, region), visible.map { it.route })
        assertEquals(3, visible.sumOf { EarningsCalculator.rings(it.route.routeType) })
        assertEquals(ShiftDistance(66.5, 2, 2), shiftDistance(visible,
            mapOf(1L to 22.0, 2L to 44.5, 3L to 999.0, 4L to 210.0)))
    }

    @Test fun missingDistanceIsDifferentFromZeroAndCorrectionsReplaceOldValue() {
        val rows = listOf(summary(regular), summary(region))
        assertEquals(ShiftDistance(null, 0, 2), shiftDistance(rows, emptyMap()))
        assertEquals(ShiftDistance(0.0, 1, 2), shiftDistance(rows, mapOf(2L to 0.0)))
        val distances = mutableMapOf(1L to 22.0, 2L to 44.5)
        distances[2L] = 45.25
        assertEquals(ShiftDistance(67.25, 2, 2), shiftDistance(rows, distances))
    }
}
