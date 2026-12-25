package cz.courierledger.trips

import cz.courierledger.db.RouteType
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.RouteMoneyInput
import cz.courierledger.ocr.OcrText
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class RouteCheckTest {
    private val a = Card("Javorová 7", 4)
    private val b = Card("Javorová 7", 6)
    private val c = Card("Polní 11", 5)

    @Test fun requiresTheRemainingCounter() {
        assertEquals(14, RouteCheck.expected("Zbýv. zakázek\n14"))
        assertEquals(8, RouteCheck.expected("Zbyv zakazek: 8"))
        assertNull(RouteCheck.expected("Začni nakládku na rampě 10"))
        assertNull(RouteCheck.expected("Objednávek 399"))
        assertNull(RouteCheck.expected("Zbýv. zakázek 08:15"))
        assertNull(RouteCheck.expected("Zbýv. zakázek 0"))
        assertNull(RouteCheck.expected("Zbýv. zakázek 12\nZbýv. zakázek 13"))
    }

    @Test fun twoOrdersOnSameStreetPaidInFull() {
        val all = RouteCheck.extend(emptyList(), listOf(a,b), 2)
        assertEquals(1,RouteCheck.repeats(all).size)
        val checked = RouteCheck.reconcile(all,listOf(b.copy(tip = 5000),a.copy(tip = 2000)))
        RouteCheck.validate(checked,2,true)
        val value = EarningsCalculator.route(RouteMoneyInput(LocalDate.of(2026,12,16), RouteType.OT,
            checked.size, checked.sumOf { it.tip!! }))
        assertEquals(10_000L,value.base.hellers)
        assertEquals(17_000L,value.gross.hellers)
    }

    @Test fun twoIdenticalRowsInOneFrameRequireReview() {
        val all = RouteCheck.extend(emptyList(), listOf(a,a), 2)
        assertEquals(2,all.size)
        val unresolved = RouteCheck.reconcile(all,listOf(a.copy(tip = 0L)))
        assertTrue(unresolved.all { it.tip == null })
        assertThrows(IllegalArgumentException::class.java) { RouteCheck.validate(unresolved,2,true) }
    }

    @Test fun stitchOverlappingScrollAndIgnoreAlreadyReadFrame() {
        val first = RouteCheck.extend(emptyList(),listOf(a,b),4)
        val next = RouteCheck.extend(first,listOf(b,c),4)
        assertEquals(3,next.size)
        assertEquals(next,RouteCheck.extend(next,listOf(a,b),4))
        assertEquals(next,RouteCheck.extend(next,listOf(b,c),4))
        assertThrows(IllegalArgumentException::class.java) { RouteCheck.validate(next,4,false) }
    }

    @Test fun neverInventATipAndNeverOverwriteAManualValue() {
        val rows = listOf(Stop(a.address,a.bags,300L),Stop(c.address,c.bags))
        assertEquals(rows,RouteCheck.reconcile(rows,listOf(a.copy(tip = 5500L),c)))
        val knownZero = RouteCheck.reconcile(rows,listOf(c.copy(tip = 0L)))
        RouteCheck.validate(knownZero,2,true)
    }

    @Test fun repeatedCargoRequiresCorrection() {
        val rows = listOf(Stop(a.address,4,0L,cargo="abc"),Stop(b.address,6,0L,cargo="ABC "))
        assertThrows(IllegalArgumentException::class.java) { RouteCheck.validate(rows,2,true) }
        RouteCheck.validate(rows.mapIndexed { i,r -> r.copy(cargo="A$i") },2,true)
    }

    @Test fun readsCzechAddressBagsAndMoney() {
        val frame = OcrText("Historie zakázek\nJavorová 7\nPraha 13\nTašky 4\nDýško 20,50 Kč",.95)
        assertEquals(listOf(a.copy(tip=2050L)), FrameReader.cards(frame,true))
        assertEquals(listOf(a), FrameReader.cards(frame,false))
    }
}
