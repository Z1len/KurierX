package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import org.junit.Assert.*
import org.junit.Test

class OrderFieldsTest {
    private fun read(bags: String) = FrameReader.cards(
        OcrText("Eva Vzor\nSmyšlená 37\nTašky: $bags",.9),false
    ).single().bags

    @Test fun lostCategoryLettersAreNotTotals() {
        for (row in listOf(
            "A(3) - C(3) - (0) - (6)",
            "A(3) - (3) - F(0) - (6)",
            "A(3) - (3) - (0) - (6)",
            "(3) - C(3) - F(0) - (6)",
            "A(3) - C(3) - F(O) - (6) 18",
            "A(3) - C(3) - F(0) - (0)",
            "A[3] – C[3] – F[0] – [6]",
            "A(3)\n- (3)\n- F(0)\n- (6)"
        )) assertEquals(row,6,read(row))
        assertEquals(11,read("A(2) - (8) - F(1) - (11)"))
        assertEquals(2,read("A(0) - C(0) - F(2)"))
        assertEquals(4,read("C(2) - F(0) - (4)"))
    }

    @Test fun noPartialCountCanBecomeAFinalReading() {
        for (row in listOf(
            "A(3) - C(3) - (0)",
            "A(3) - (3)",
            "A(3) - C(3) - F(0) - (3)",
            "A(3) - C(3) - F(0) - (8)",
            "A(0) - C(0) - F(0) - (0)",
            "F(0)", "0", "A(2) - F(1) - (2)"
        )) assertEquals(row,UNKNOWN_BAGS,read(row))
    }

    @Test fun duplicateAccountAndWarningRemainSeparateFromTheStreet() {
        for (s in listOf("Eva Vzorová (Eva Vzorová)", "⚠ Eva Vzorová (Eva Vzo",
            "Eva Vzorová Eva Vzorová", "A Eva Vzorová ›", "Δ Eva Vzorová")) {
            val text = "$s\nPokusná 7/1, Testov 10110\nDýško: 0,00 Kč\nTašky: A(4) - C(3) - F(0) - (7)"
            val card = FrameReader.cards(OcrText(text,.92),false).single()
            assertEquals(s,"Eva Vzorová",card.fullName)
            assertEquals("Pokusná 7/1, Testov 10110",card.address)
            assertEquals(7,card.bags)
            assertEquals(0L,card.suggestedTip)
            assertNull(card.tip)
        }
    }

    @Test fun sameScreenWithThreeIndependentOrdersSurvivesSavingAndHistoryCheck() {
        val lines = mutableListOf<OcrLine>()
        fun at(label: String, x: Int, y: Int, width: Int) {
            lines += OcrLine(label,x,y,x+width,y+21,.96f)
        }
        val names = listOf("A Jan Vzor","Eva Testovací","Jana Vzorová (Jana Vzorová)")
        val expectedNames = listOf("Jan Vzor","Eva Testovací","Jana Vzorová")
        val formulas = listOf("A(3) - C(3) - (0) - (6)", "A(3) - (3) - F(0) - (6)", "A(4) - C(3) - F(0) - (7)")
        for (i in names.indices) {
            val y=90+300*i
            if (i>0) at("09:00 - 10:00",350,y-45,160)
            at(names[i],10,y,350)
            at("Smyšlená " + (i+1) + ", Testov 10110",10,y+30,285)
            if (i==0) at("Patro: 5, Zvonek: ABC",10,y+60,205)
            at("Cena:",10,y+90,61)
            at(if (i==2) "596,04 Kč" else "0,00 Kč",310,y+90,110)
            at("Dýško:",10,y+119,71)
            at(if (i==2) "0,00 Kč" else "20,00 Kč",315,y+119,100)
            at("Tašky:",10,y+148,71)
            at(formulas[i],175,y+148,240)
            at("Typ platby:",10,y+177,117)
            at("Placeno kartou",250,y+177,185)
        }
        val frame = OcrText("",.93,lines.reversed())
        val reader = ListCapture()
        var stops = emptyList<Stop>()
        repeat(3) {
            stops = reader.read(stops,FrameReader.locate(frame,false,0L),18,600,1080).rows
        }
        assertEquals(expectedNames,stops.map { it.fullName })
        assertEquals(listOf(6,6,7),stops.map { it.bags })
        assertEquals(listOf("5","",""),stops.map { it.floor })
        assertEquals(listOf(2000L,2000L,0L),stops.map { it.suggestedTip })
        assertTrue(stops.all { it.tip == null })
        val history = FrameReader.cards(frame,true)
        val checked = RouteCheck.reconcile(stops,history)
        assertEquals(listOf(2000L,2000L,0L),checked.map { it.tip })
        assertEquals(4000L,checked.sumOf { it.tip!! })
    }

    @Test fun tiltedHistoryHeadingWithDeviceNumberIsNotAnOrder() {
        val text = "F15 LA . 41 85\nE Historie zakázek 12987\neva Vzor (Eva Vzor)\nSmyšlená 37\nDýško: 0,00 Kč\nTašky: A(4) - C(3) - F(0) - (7)"
        val order = FrameReader.cards(OcrText(text,.95),false).single()
        assertEquals("Eva Vzor",order.fullName)
        assertEquals("Smyšlená 37",order.address)
        assertEquals(7,order.bags)
    }

    @Test fun acceptDetachedAmountAndProtectAgainstNeighbouringPrice() {
        fun plan(s: String) = FrameReader.cards(OcrText("Smyšlená 4\n$s",.95),false).single()
        assertEquals(2020L,plan("Cena: 123,00 Kč\nDýško:\n20, 20 K č").suggestedTip)
        assertNull(plan("Cena:\nDýško:\n899,00 Kč\n20,00 Kč").suggestedTip)
        assertNull(plan("Dýško:\n899,00 Kč\n20,00 Kč").suggestedTip)
        assertNull(plan("Cena:\nDýško:\n899,00 Kč").suggestedTip)
        assertEquals(1500L,plan("Dyško: 15,00").suggestedTip)
        assertNull(plan("Cena: 99,00 Kč\nDýško:").suggestedTip)
        assertNull(plan("Dýško:\nCena: 99,00 Kč").suggestedTip)
        assertTrue(FrameReader.cards(OcrText("Smyšlená 4\nDýško: 15,00",.9),true).isEmpty())
    }

    @Test fun clippedPriceLabelAndMisreadCurrencyNeverSplitAnOrder() {
        for (currency in listOf("Ko", "K0", "Kо")) {
            val text = "Eva Vzorová\nModelová 123/4, Testov 10000\n" +
                "ena 1 234,56 $currency\nDýško: 0,00 Kč\nTašky: A(3) - C(3) - F(0) - (6)"
            val cards = FrameReader.cards(OcrText(text,.93),false)
            assertEquals(currency,1,cards.size)
            assertEquals("Modelová 123/4, Testov 10000",cards.single().address)
            assertEquals(6,cards.single().bags)
            assertEquals(0L,cards.single().suggestedTip)
            val votes = ScanVotes()
            votes.cards(cards,false)
            val saved = RouteCheck.extend(emptyList(),votes.cards(cards,false),12)
            assertEquals(1,saved.size)
            assertEquals(6,saved.single().bags)
        }
    }

    @Test fun numberedStreetsAndRealLocalitiesSurviveAmountExclusion() {
        for (address in listOf("17. listopadu 123/4, Testov 10000", "Vzorová 72, Kopaniny 12345")) {
            val card=FrameReader.cards(OcrText("Eva Vzorová\n$address\nDýško: 0,00 Kč\nTašky: 6",.93),false).single()
            assertEquals(address,card.address)
            assertEquals(6,card.bags)
        }
    }


    @Test fun ambiguousCurrencyIsExcludedWithoutGuessingATip() {
        val text="Eva Vzorová\nModelová 123/4, Testov 10000\nCena: 99,00 Kč\n" +
            "Dýško: 20,00 Ko\nTašky: 6"
        val card=FrameReader.cards(OcrText(text,.93),false).single()
        assertEquals("Modelová 123/4, Testov 10000",card.address)
        assertNull(card.suggestedTip)
        assertTrue(FrameReader.cards(OcrText(text,.93),true).isEmpty())
    }

    @Test fun semicolonOnTipLabelPreservesInlineAndDetachedAmounts() {
        for (history in listOf(false,true)) {
            for ((printed,expected) in listOf("0,00 Kč" to 0L,"12,50 Kč" to 1250L)) {
                for (detail in listOf("Dýško; $printed","Dýško;\n$printed")) {
                    val text="Eva Vzorová\nSmyšlená 12/8, Testov 10000\n" +
                        "Cena: 99,00 Kč\n$detail\nTašky: 6"
                    val card=FrameReader.cards(OcrText(text,.93),history).single()
                    assertEquals(detail,expected,if (history) card.tip else card.suggestedTip)
                }
            }
        }
    }

    @Test fun semicolonNeverMakesANeighbouringPriceBecomeATip() {
        for (detail in listOf(
            "Cena;\nDýško;\n899,00 Kč",
            "Cena;\nDýško;\n899,00 Kč\n20,00 Kč",
            "Dýško;\n899,00 Kč\n20,00 Kč",
            "Cena; 99,00 Kč\nDýško;",
            "Dýško;\nCena: 99,00 Kč"
        )) {
            val frame=OcrText("Eva Vzorová\nSmyšlená 12/8, Testov 10000\n$detail\nTašky: 6",.93)
            assertNull(detail,FrameReader.cards(frame,false).single().suggestedTip)
            assertTrue(detail,FrameReader.cards(frame,true).isEmpty())
        }
    }

}
