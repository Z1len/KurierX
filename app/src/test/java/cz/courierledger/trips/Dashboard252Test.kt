package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import org.junit.Assert.*
import org.junit.Test

class Dashboard252Test {
    private fun box(s: String, x: Int, y: Int, width: Int = 24, height: Int = 20) =
        OcrLine(s, x - width / 2, y - height / 2, x + width / 2, y + height / 2, .91f)

    @Test fun missingLetterAndMergedCaptionBindToTheFirstCellOnly() {
        val label = box("Zbý. zakázek Odjetých kol", 250, 340, 280)
        val laps = box("3", 325, 376)
        val count = box("27", 175, 377)
        val frame = OcrText("", .9, listOf(count, label, laps))
        assertEquals(27, RouteCheck.expected(frame))
        assertEquals(27, RouteCheck.expected("Zbý. zakázek\n27"))
        assertNull(RouteCheck.expected(frame.copy(lines = listOf(label, laps))))
        assertNull(RouteCheck.expected("Zbý. zakázek 09:11"))
        assertNull(RouteCheck.expected("Zbý. zakázek\n3  09:11"))
    }

    @Test fun tiltedWordsUseTheSameColumnEvenWhenTheLapsNumberIsHigher() {
        for (sign in listOf(-1,1)) {
            val header = listOf(box("Zbj.", 140, 320, 52), box("zakézek", 210, 320 + sign * 13, 80))
            val count = box("I6", 174 - sign * 7, 357 + sign * 6)
            val laps = box("6", 333, 357 + sign * 34)
            val frame = OcrText("",.8,header,listOf(laps,count) + header)
            assertEquals(16, RouteCheck.expected(frame))
            assertNull(RouteCheck.expected(frame.copy(elements = listOf(laps) + header)))
            assertNull(RouteCheck.expected(frame.copy(elements = frame.elements + box("14", 178, 358))))
        }
    }

    @Test fun blurredCaptionNeedsCorroboratingHeadingsAndTwoNumbers() {
        for (rise in listOf(-23, 0, 27)) {
            val count = box("9", 122, 283)
            val laps = box("0", 284, 283 + rise)
            val fixed = listOf(
                box("Sklad", 134, 116, 56), box("Teplota", 288, 126 + rise, 80),
                box("sklad", 600, 158, 60), box("00:12", 450, 289 + rise, 60),
                box("Odjetých kol", 283, 248 + rise, 110), box("Odhad", 456, 258, 76),
                box("43", 440, 176), box("26", 130, 395), box("42", 80, 155)
            )
            fun read(b: List<OcrLine>) = RouteCheck.expected(OcrText("",.9,b.reversed()))
            assertEquals(9, read(fixed + count + laps))
            assertNull(read(fixed + laps))
            assertNull(read(fixed + count))
            assertNull(read(fixed.drop(1) + count + laps))
        }
    }

    @Test fun explicitZeroIsKnownAndCanFillAnUnreadCount() {
        val partial = Card("Testovací 7", UNKNOWN_BAGS)
        val zero = partial.copy(bags=0)
        val base = RouteCheck.extend(emptyList(),listOf(partial),1)
        RouteCheck.validate(base,1,false)
        val complete = RouteCheck.extend(base,listOf(zero),1)
        assertEquals(0, complete.single().bags)
        assertEquals(complete, RouteCheck.extend(complete,listOf(partial.copy(bags=8)),1))
        assertEquals(complete, RouteCheck.extend(complete,listOf(partial),1))
        val manual = Stop(partial.address,0)
        assertEquals(listOf(manual),RouteCheck.extend(listOf(manual),listOf(partial.copy(bags=2)),1))
    }

    @Test fun historyMayCompleteAnUnreadCountButCannotChangeTheManualTip() {
        val partial = Stop("Testovací 19", UNKNOWN_BAGS)
        val reading = Card(partial.address,5,tip=500L)
        val result = RouteCheck.reconcile(listOf(partial),listOf(reading.copy(bags=UNKNOWN_BAGS),reading))
        assertEquals(5,result.single().bags)
        assertEquals(500L,result.single().tip)
        val manual = partial.copy(tip=200L)
        assertEquals(listOf(manual), RouteCheck.reconcile(listOf(manual),listOf(reading)))
        assertEquals(5, RouteCheck.reconcile(listOf(manual),listOf(reading.copy(tip=200L))).single().bags)
        val zero = Stop(partial.address,0)
        val matched = RouteCheck.reconcile(listOf(zero),listOf(reading.copy(bags=UNKNOWN_BAGS)))
        assertEquals(0,matched.single().bags)
        assertEquals(500L,matched.single().tip)
        assertEquals(listOf(zero), RouteCheck.reconcile(listOf(zero),listOf(reading)))
        RouteCheck.validate(listOf(manual),1,true)
        assertThrows(IllegalArgumentException::class.java) {
            RouteCheck.validate(listOf(manual.copy(bags=-2)),1,true)
        }
    }
}
