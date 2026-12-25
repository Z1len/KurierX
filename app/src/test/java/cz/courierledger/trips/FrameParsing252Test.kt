package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tan

class FrameParsing252Test {
    // Detector boxes grow taller as the phone rotates. Simulate row-dependent
    // tilt as well, so each right-hand column can need a different correction.
    private fun tilted(angle: Double, perspective: Double): OcrText {
        val lines = mutableListOf<OcrLine>()
        fun at(label: String, x: Int, y: Int, width: Int) {
            val slope = tan(Math.toRadians(angle)) + (y-380)*perspective
            val center = (y + (x+width/2)*slope).roundToInt()
            val half = (10 + abs(slope)*width/2).roundToInt()
            lines += OcrLine(label,x,center-half,x+width,center+half,.90f)
        }
        for (i in 0..1) {
            val y = 110 + 310*i
            at("01. 05. 2026 08:15",130,y,200)
            at("08:00 - 09:00",470,y,140)
            at(if (i == 0) "Jana Zkušební" else "Jan Vzor",80,y+40,155)
            at("Smyšlená " + (31+i) + "/7, Testov 10110",80,y+68,335)
            at(if (i == 0) "Patro: jídelna" else "Patro: 5.",80,y+94,115)
            at("Cena:",80,y+125,60)
            at("700,00 Kč",483,y+125,110)
            at("Dýško:",80,y+155,75)
            at(if (i == 0) "10,00 Kč" else "0,00 Kč",493,y+155,100)
            at("Tašky:",80,y+185,70)
            at("A(2) - C(1) - F(1) - (4)",347,y+185,248)
        }
        return OcrText("",.90,lines.reversed())
    }

    @Test fun rotatedAndTrapezoidBoxesRetainTheirOwnRows() {
        for ((angle,perspective) in listOf(-10.0 to 0.0,10.0 to 0.0,0.0 to -.00035,0.0 to .00035)) {
            val cards = FrameReader.cards(tilted(angle,perspective),false)
            assertEquals(2,cards.size)
            assertEquals(listOf("Jana Zkušební","Jan Vzor"),cards.map { it.fullName })
            assertEquals(listOf("Smyšlená 31/7, Testov 10110","Smyšlená 32/7, Testov 10110"),cards.map { it.address })
            assertEquals(listOf("jídelna","5"),cards.map { it.floor })
            assertEquals(listOf(1000L,0L),cards.map { it.suggestedTip })
            assertTrue(cards.all { it.bags == 4 && it.window == "08:00 – 09:00" && it.tip == null })
        }
    }

    @Test fun floorAndWindowDoNotLeakIntoStreetOrNeighbour() {
        val input = "Eva Vzor\nPokusná 17, Testov 10110 Patro: 7.\nPlánovaný příjezd\n" +
            "08:00 - 09:00\nJan Zkušební\nPokusná 19, Testov 10110\nPatro:\n4.\nTašky: 3"
        val rows = FrameReader.cards(OcrText(input,.92),false)
        assertEquals(2,rows.size)
        assertEquals("Pokusná 17, Testov 10110",rows[0].address)
        assertEquals("7",rows[0].floor)
        assertEquals("",rows[0].window)
        assertEquals(UNKNOWN_BAGS,rows[0].bags)
        assertEquals("4",rows[1].floor)
        assertEquals("08:00 – 09:00",rows[1].window)
        assertEquals(3,rows[1].bags)
    }

    @Test fun impossibleOcrZeroIsUnconfirmedUntilTheCourierChecksIt() {
        fun read(tail: String) = FrameReader.cards(OcrText("Jan Vzor\nPokusná 9\n$tail",.9),false).single().bags
        assertEquals(UNKNOWN_BAGS,read(""))
        assertEquals(UNKNOWN_BAGS,read("Tašky:"))
        assertEquals(UNKNOWN_BAGS,read("Tašky: A(1) - C(0)"))
        assertEquals(UNKNOWN_BAGS,read("Tašky: A(O) - C(O) - F(O)"))
        assertEquals(UNKNOWN_BAGS,read("Tašky: 0"))
        assertEquals(UNKNOWN_BAGS,read("Tašky: A(0) - C(0) - F(0)"))
        assertEquals(5,read("Tašky:\nA(3)-C(1)-F(1)"))
    }

    @Test fun reappearingCardRestoresFieldsFromMultipleObservations() {
        val votes = ScanVotes()
        val a = Card("Pokusná 82",UNKNOWN_BAGS,firstName="Jana",lastName="Zkušební",floor="6")
        val b = Card("Pokusná 82, Testov 10110",2)
        assertTrue(votes.cards(listOf(a),false).isEmpty())
        assertEquals("Jana Zkušební",votes.cards(listOf(b),false).single().fullName)
        val merged = votes.cards(listOf(b.copy(bags=UNKNOWN_BAGS,window="10:00 – 11:00")),false).single()
        assertEquals(b.address,merged.address)
        assertEquals("6",merged.floor)
        assertEquals(2,merged.bags)
        assertEquals("10:00 – 11:00",merged.window)
        assertTrue(votes.cards(listOf(b.copy(address="Pokusná 82, Jiné 20900")),false).isEmpty())
    }

    @Test fun sameHouseDoesNotMixCustomersWhenOneScrollsAway() {
        val votes = ScanVotes()
        val a = Card("Smyšlená 9",2,firstName="Jan",lastName="Vzor",floor="2")
        val b = Card(a.address,0,firstName="Eva",lastName="Zkušební",floor="4")
        assertTrue(votes.cards(listOf(a,b),false).isEmpty())
        assertEquals(listOf(a,b),votes.cards(listOf(a,b),false))
        assertEquals(b,votes.cards(listOf(b.copy(bags=UNKNOWN_BAGS,floor="")),false).single())
        assertTrue(ScanVotes().run {
            cards(listOf(a),false)
            cards(listOf(b),false).isEmpty()
        })
    }

    @Test fun overlappingReadsDoNotCollapseTwoRealOrdersAtTheSameHouse() {
        val lines = listOf(
            OcrLine("Jana Vzor",80,40,230,62,.91f),
            OcrLine("Testovací 21",80,70,260,92,.93f),
            OcrLine("Testovací 21",81,73,262,95,.95f),
            OcrLine("Tašky: 4",80,102,220,123,.91f),
            OcrLine("Jan Test",80,230,230,252,.91f),
            OcrLine("Testovací 21",80,260,260,282,.95f),
            OcrLine("Tašky: 6",80,292,220,313,.91f)
        )
        val cards = FrameReader.cards(OcrText("",.91,lines),false)
        assertEquals(listOf("Jana Vzor","Jan Test"),cards.map { it.fullName })
        assertEquals(listOf(4,6),cards.map { it.bags })
    }

    @Test fun repeatedFramesOnlyFillMissingFieldsAndDoNotDuplicate() {
        val a = Card("Smyšlená 9",1,firstName="Eva")
        val votes = ScanVotes()
        var stops = emptyList<Stop>()
        for (n in listOf(1,2,2,2,2,2)) {
            val accepted = votes.cards(listOf(a.copy(bags=n)),false)
            if (n == 2 && stops.isEmpty()) assertEquals(UNKNOWN_BAGS,accepted.single().bags)
            stops = RouteCheck.extend(stops,accepted,6)
        }
        assertEquals(2,stops.single().bags)
    }

    @Test fun navigationGlyphsCanOnlyUncoverATipHint() {
        for (glyph in listOf("O", "JI|", "|||")) {
            val ocr = OcrText("Jan Vzor\nPokusná 7\nCena: 99,00 Kč\nDýško: $glyph 14,50 Kč",.93)
            assertEquals(1450L,FrameReader.cards(ocr,false).single().suggestedTip)
            assertTrue(FrameReader.cards(ocr,true).isEmpty())
        }
        val invalid = OcrText("Jan Vzor\nPokusná 7\nDýško: ?\nCena: 99,00 Kč",.93)
        assertNull(FrameReader.cards(invalid,false).single().suggestedTip)
    }
}
