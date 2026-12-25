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
        assertEquals(listOf(a.copy(suggestedTip=2050L)), FrameReader.cards(frame,false))
    }

    @Test fun preservesPostcodesAndAddsBagCategories() {
        val label = "Testovací 123/4, Město 100 00"
        val frame = OcrText("$label\nTašky: A(2) - C(1) - F(1)\nDýško: 0,00 Kč",.9)
        assertEquals(listOf(Card(label,4,0L)),FrameReader.cards(frame,true))
        val split = OcrText("Testovací\n123/4, Město 100 00\nTašky 4",.9)
        assertEquals(listOf(Card(label,4)),FrameReader.cards(split,false))
    }

    @Test fun filtersEarlierRunsButDoesNotTreatOrderTimeAsCompletionTime() {
        val day = LocalDate.of(2026,12,16).atStartOfDay(java.time.ZoneId.systemDefault())
        val start = day.plusHours(8).toInstant().toEpochMilli()
        val end = day.plusHours(11).toInstant().toEpochMilli()
        val text = "Doručeno v 07:10\nJavorová 7\nTašky 4\nDýško 29,00 Kč"
        assertTrue(FrameReader.cards(OcrText(text,.95),true,start,end).isEmpty())
        val valid = text.replace("Doručeno v","Objednáno")
        assertEquals(1,FrameReader.cards(OcrText(valid,.95),true,start,end).size)
    }

    @Test fun arrivalRequiresDepartureAndRejectsNoisyLocations() {
        assertEquals(Arrival.AT_START, Arrival.AT_START.observe(25.0,12.0))
        val away = Arrival.AT_START.observe(1000.0,15.0)
        assertEquals(Arrival.AWAY,away)
        assertEquals(away,away.observe(80.0,260.0))
        assertEquals(Arrival.SUGGEST,away.observe(80.0,20.0))
        assertEquals(Arrival.DISMISSED,Arrival.DISMISSED.observe(25.0,12.0))
    }

    @Test fun cancellationsAreExplicitAndDoNotRemoveTheOtherCustomer() {
        val orders = listOf(Stop(a.address,4,0L),Stop(a.address,4,cancelled=true),Stop(a.address,4,1500L))
        RouteCheck.validate(orders,3,true)
        val paid = RouteCheck.delivered(orders)
        assertEquals(2,paid.size)
        assertEquals(1500L,paid.sumOf { it.tip!! })
    }

    @Test fun doNotCountSameUntimedAddressFromPreviousRun() {
        val plan = listOf(Stop(a.address,a.bags))
        val earlier = setOf(a.key)
        val untimed = a.copy(tip=1200L)
        assertEquals(plan,RouteCheck.reconcile(plan,listOf(untimed),earlier))
        assertEquals(1200L,RouteCheck.reconcile(plan,listOf(untimed.copy(timed=true)),earlier).single().tip)
    }

    @Test fun cargoRequiresLabelAndMustNotBeCountedTwiceAcrossRings() {
        assertEquals("AA123", RouteCheck.readCargo("Cargo: AA-123"))
        assertNull(RouteCheck.readCargo("Objednávka 12345"))
        assertNull(RouteCheck.readCargo("Cargo: 12345\nCargo: 67890"))
        assertThrows(IllegalArgumentException::class.java) {
            RouteCheck.checkCargo(listOf(Stop(a.address,cargo="aa-123")),setOf("AA123"))
        }
        RouteCheck.checkCargo(listOf(Stop(a.address,cargo="aa-124")),setOf("AA123"))
    }

    @Test fun keepCzechHouseNumberOrder() {
        val pair = listOf(Card("Polní 12/3",2),Card("Polní 3/12",2))
        val all = RouteCheck.extend(emptyList(), pair, 2)
        assertTrue(RouteCheck.repeats(all).isEmpty())
        assertEquals(2,RouteCheck.extend(all.take(1),pair.drop(1),2).size)
    }

    @Test fun conflictingTipsAreNeverGuessed() {
        val plan = listOf(Stop(a.address,a.bags))
        assertEquals(plan, RouteCheck.reconcile(plan,listOf(a.copy(tip=0),a.copy(tip=4000))))
    }
}
