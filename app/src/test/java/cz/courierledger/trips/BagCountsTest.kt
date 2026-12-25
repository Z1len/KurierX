package cz.courierledger.trips

import cz.courierledger.db.RouteType
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.RouteMoneyInput
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BagCountsTest {
    private val missing = Stop("Testovací 11", UNKNOWN_BAGS, 1000L)
    private val zero = Stop("Testovací 12", 0, 0L)
    private val three = Stop("Testovací 13", 3, 2000L)

    @Test fun unknownAndExplicitZeroSurviveBothEditors() {
        assertEquals("?", bagLabel(UNKNOWN_BAGS))
        assertEquals("0", bagLabel(0))
        assertEquals("", bagInput(UNKNOWN_BAGS))
        assertEquals("0", bagInput(0))
        for (n in listOf(UNKNOWN_BAGS, 0, 1, 999)) assertEquals(n, bagsFromInput(bagInput(n)))
        assertEquals(UNKNOWN_BAGS, bagsFromInput("  "))
        assertEquals(7, bagsFromInput("7"))
    }

    @Test fun totalsKeepUnknownVisibleAndIgnoreCancellations() {
        assertEquals("?", bagTotal(listOf(missing)))
        assertEquals("0", bagTotal(listOf(zero)))
        assertEquals("0 + ?", bagTotal(listOf(zero, missing)))
        assertEquals("3 + ?", bagTotal(listOf(missing, three, missing, zero)))
        assertEquals("3", bagTotal(listOf(three, missing.copy(cancelled = true), zero)))
        assertEquals("0", bagTotal(listOf(zero, three.copy(cancelled = true))))
        assertEquals("5", bagTotal(listOf(missing.copy(bags = bagsFromInput("2")), three)))
    }

    @Test fun missingBagsPersistWithoutChangingOrderCountOrPay() {
        val rows = listOf(missing, zero, three)
        RouteCheck.validate(rows, 3, false)
        RouteCheck.validate(rows, 3, true)
        val orders = RouteCheck.delivered(rows).mapIndexed { i, stop ->
            stop.toSavedOrder(1L, i + 1L, stop.key)
        }
        assertEquals(listOf(-1, 0, 3), orders.map { it.packages })
        val bill = EarningsCalculator.route(RouteMoneyInput(
            LocalDate.of(2026, 12, 16), RouteType.OT, orders.size, orders.sumOf { it.tipHellers }
        ))
        assertEquals(15_000L, bill.base.hellers)
        assertEquals(18_000L, bill.gross.hellers)
        assertThrows(IllegalArgumentException::class.java) {
            RouteCheck.validate(listOf(missing.copy(bags = -2)), 1, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RouteCheck.validate(listOf(missing.copy(tip = null)), 1, true)
        }
    }
}
