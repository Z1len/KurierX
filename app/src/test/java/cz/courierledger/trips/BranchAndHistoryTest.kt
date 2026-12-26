package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BranchAndHistoryTest {
    private val business = Card("Smyšlená 37, Testov 10110", 4,
        firstName = "Ukázková", lastName = "Pobočka s.r.o.")
    private val other = business.copy(address = "Pokusná 37, Testov 10110")
    private val town = business.copy(address = "Pokusná 37, Vzorkov 20220")

    private fun box(c: Card, y: Int = 480) =
        LocatedCard(c, OcrLine(c.address, 150, y, 850, y + 280, .95f))

    @Test fun oneBusinessAtDifferentBranchesCanScrollIntoTheSamePosition() {
        val capture = ListCapture()
        var rows = emptyList<Stop>()
        for (c in listOf(business, other, town, business)) {
            repeat(3) { rows = capture.read(rows, listOf(box(c)), 8, 1080, 1920).rows }
        }
        assertEquals(listOf(business.stop(), other.stop(), town.stop()), rows)
    }

    @Test fun overlappingPagesWithOneCompanyAndAdjacentNumbersReconcileInDeliveryOrder() {
        val neighbour = other.copy(address = "Pokusná 38, Testov 10110")
        val capture = ListCapture()
        var plan = emptyList<Stop>()
        val first = listOf(box(business),box(other,950))
        val second = listOf(box(other),box(neighbour,950))
        for (page in listOf(first,second,first)) {
            repeat(3) { plan = capture.read(plan,page,8,1080,1920).rows }
        }
        assertEquals(listOf(business.stop(), other.stop(), neighbour.stop()),plan)
        val history = listOf(neighbour.copy(tip = 0L), business.copy(tip = 2200L), other.copy(tip = 300L))
        val plain = history.map { it.copy(lastName = "Pobočka sro") }
        val votes = ScanVotes()
        assertEquals(emptyList<Card>(),votes.cards(history,true))
        val checked = RouteCheck.reconcile(plan,votes.cards(plain,true))
        assertEquals(listOf(2200L,300L,0L),checked.map { it.tip })
        assertEquals(listOf(2,0,1),RouteCheck.visibleSlots(checked,plain,true))
        assertEquals(checked,RouteCheck.reconcile(checked,history.reversed()))
        assertEquals(plan.map { it.fullName },checked.map { it.fullName })
    }

    @Test fun nameDroppingOutCanKeepOnlyAnExactStationaryBadge() {
        val capture = ListCapture()
        val rows = listOf(business.stop())
        fun observe(c: Card, y: Int = 480) = capture.read(rows,listOf(box(c,y)),8,1080,1920)
        val clipped = business.copy(firstName = "",lastName = "",floor = "9")
        assertNull(observe(clipped.copy(floor = "")).slots.single())
        assertEquals(0,observe(business).slots.single())
        val same = observe(clipped,487)
        assertEquals(0,same.slots.single())
        assertEquals(rows,same.rows)
        assertNull(observe(clipped.copy(bags = UNKNOWN_BAGS)).slots.single())
        assertNull(observe(clipped,990).slots.single())
    }

    @Test fun paidAmountCannotIdentifyACustomerEvenWhenBothAreVisible() {
        val rows = listOf(business.stop().copy(tip = 0L),business.stop())
        val zero = business.copy(tip = 0L)
        assertEquals(rows,RouteCheck.reconcile(rows,listOf(zero)))
        assertNull(RouteCheck.visibleSlots(rows,listOf(zero),true).single())
        assertEquals(listOf(null,null),RouteCheck.visibleSlots(rows,listOf(zero,zero),true))
    }

    @Test fun identicalZerosFromDifferentCustomersOrTownsDoNotFillOneClippedStop() {
        val partial = listOf(Stop("Pokusná 37",other.bags))
        val zero = other.copy(tip = 0L)
        val stranger = zero.copy(firstName = "Jan",lastName = "Vzor")
        for (alternative in listOf(stranger,town.copy(tip = 0L))) {
            assertEquals(partial,RouteCheck.reconcile(partial,listOf(zero,alternative)))
            assertEquals(partial,RouteCheck.reconcile(partial,listOf(alternative,zero)))
        }
    }

    @Test fun streetAloneDoesNotBookAnUnidentifiedTip() {
        val rows = listOf(other.stop())
        val cut = Card("Pokusná 37",UNKNOWN_BAGS,tip = 1700L)
        assertEquals(rows,RouteCheck.reconcile(rows,listOf(cut)))
        val checked = RouteCheck.reconcile(rows,listOf(cut.copy(bags = other.bags)))
        assertEquals(1700L,checked.single().tip)
        assertNull(RouteCheck.visibleSlots(checked,listOf(cut),true).single())
    }

    @Test fun clippedLocalityCannotBypassTheEarlierRunCheck() {
        val short = other.copy(address = "Pokusná 37",tip = 0L)
        val full = other.copy(tip = 0L)
        for ((current,previous) in listOf(short to full,full to short)) {
            val rows = listOf(current.stop())
            val earlier = setOf(previous.key)
            assertEquals(rows,RouteCheck.reconcile(rows,listOf(current),earlier))
            val timed = RouteCheck.reconcile(rows,listOf(current.copy(timed = true)),earlier)
            assertEquals(0L,timed.single().tip)
        }
        val separate = setOf(other.copy(address = "Pokusná 37/2, Testov 10110").key)
        assertEquals(0L,RouteCheck.reconcile(listOf(short.stop()),listOf(short),separate).single().tip)
    }
}
