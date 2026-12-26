package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BadgeParsingTest {
    @Test fun rightHandBadgesDoNotBecomeAddressesNamesOrAmounts() {
        val rows = mutableListOf<OcrLine>()
        val words = mutableListOf<OcrLine>()
        fun line(text: String, x: Int, y: Int, w: Int) = OcrLine(text,x,y,x+w,y+20,.91f)
        repeat(2) { n ->
            val y = 40 + 340*n
            rows += line("Doručeno v",65,y,119)
            rows += line("Objednáno na",390,y,135)
            rows += line("03. 04. 2026 8:32",55,y+27,180)
            rows += line("08:15 - 09:15",390,y+27,140)
            rows += line(if (n == 0) "A Modelové Centrum, s.r.o." else "[1] Vzor",15,y+62,245)
            rows += line("7",540,y+62,14)
            rows += line("Modelová ${81+n}/7c, Testov 10110",15,y+90,290)
            rows += line(if (n == 0) "Patro: 0 Zvonek: 44" else "Patro: dvůr, Zvonek: Test",15,y+118,220)
            rows += line("Cena:",15,y+156,60)
            rows += line("1 622,75 Kč O = X",269,y+156,250)
            words += line("Kč",360,y+156,25)
            rows += line("Dýš",15,y+186,33)
            rows += line("ko:",50,y+186,29)
            rows += line(if (n == 0) "0,00 KčX" else "13,25 Kč ⊕ 18+",292,y+186,160)
            words += line("Kč",360,y+186,25)
            rows += line("Taš ky:",15,y+216,71)
            rows += line("A(8) - (2) - F(1) - (11)",130,y+216,255)
            rows += line("Typ platby:",15,y+246,120)
            rows += line("Zaplatit kartou na místě",156,y+246,230)
            // Fragments on and between baselines, including a false street.
            rows += line("FOO 18",393,y+172,90)
            rows += line("= 18",394,y+216,50)
            rows += line("X 8",452,y+216,44)
        }
        val frame = OcrText("",.92,rows.reversed(),words)
        val plan = FrameReader.cards(frame,false)
        val history = FrameReader.cards(frame,true)
        for (cards in listOf(plan,history)) {
            assertEquals(listOf("Modelové Centrum s.r.o.","Vzor"),cards.map { it.fullName })
            assertEquals(listOf("Modelová 81/7c, Testov 10110","Modelová 82/7c, Testov 10110"),cards.map { it.address })
            assertEquals(listOf("0","dvůr"),cards.map { it.floor })
            assertTrue(cards.all { it.bags == 11 && it.window == "08:15 – 09:15" })
        }
        assertTrue(plan.all { it.tip == null })
        assertTrue(history.all { it.suggestedTip == null && it.timed })
        assertEquals(listOf(0L,1325L),plan.map { it.suggestedTip })
        assertEquals(listOf(0L,1325L),history.map { it.tip })
    }

    @Test fun splitFieldLabelsAndAttachedBadgesPreserveTheExplicitTipOnly() {
        for (label in listOf("D y s k o:", "Dýš ko:", "Dyšk:")) {
            val frame = OcrText("Δ Vzor\nModelová 61\nCena: 465,11 Kč $label 8,25 KčX 18+\n" +
                "Taš ky: A(2)-C(4)-F(2)-(8) = 18\nTyp platby: Placeno kartou",.91)
            val card = FrameReader.cards(frame,true).single()
            assertEquals("Vzor",card.fullName)
            assertEquals(825L,card.tip)
            assertEquals(8,card.bags)
        }
    }

    @Test fun priceAloneOrAmbiguousMoneyNeverSuppliesATip() {
        for (tail in listOf(
            "Cena: 0,00 Kč O 18+\n22,00 Kč",
            "Dýš ko: 710,00 Kč 22,00 Kč",
            "Ce na:\nDýš ko:\n710,00 Kč",
            "Cena: 77,00 Kč\nTyp platby: Placeno kartou\nDýško: 12,00 Kč"
        )) {
            val frame = OcrText("Vzor\nModelová 61\n$tail",.9)
            assertTrue(tail,FrameReader.cards(frame,true).isEmpty())
            assertNull(tail,FrameReader.cards(frame,false).single().suggestedTip)
        }
    }

    @Test fun ageBadgeCannotOverrideBagsOrSupplyAMissingTotal() {
        fun read(formula: String) = FrameReader.cards(
            OcrText("Modelová 61\nTašky: $formula = 18+",.92),false
        ).single().bags
        assertEquals(9,read("A(2) - C(4) - F(3)"))
        assertEquals(9,read("C(4) - F(3) - (9)"))
        assertEquals(UNKNOWN_BAGS,read("C(4) - F(3)"))
    }

    @Test fun timeWindowAloneDoesNotProveDeliveryTime() {
        val frame = OcrText("Doručeno v\n08:15 - 09:15\nVzor\nModelová 61\nDýško: 0,00 Kč",.92)
        val card = FrameReader.cards(frame,true).single()
        assertEquals("08:15 – 09:15",card.window)
        assertFalse(card.timed)
    }

    @Test fun retryMayLocateAMissingTipButNeverFromAnEarlierRun() {
        val day = LocalDate.of(2026,4,3).atStartOfDay(ZoneId.systemDefault())
        val start = day.plusHours(8).toInstant().toEpochMilli()
        val end = day.plusHours(10).toInstant().toEpochMilli()
        fun frame(hour: Int) = OcrText("Doručeno v Objednáno na\n03. 04. 2026 $hour:32 08:15 - 09:15\n" +
            "Vzor\nModelová 61\nCena: 200,00 Kč\nTašky: 3",.92)
        assertTrue(FrameReader.locate(frame(8),true,start,end).isEmpty())
        val partial = FrameReader.locate(frame(8),true,start,end,includeMissingTips = true).single().card
        assertTrue(partial.timed)
        assertNull(partial.tip)
        assertTrue(FrameReader.locate(frame(7),true,start,end,includeMissingTips = true).isEmpty())
    }
}
