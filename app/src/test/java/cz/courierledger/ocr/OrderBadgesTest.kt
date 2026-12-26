package cz.courierledger.ocr

import org.junit.Assert.*
import org.junit.Test

class OrderBadgesTest {
    @Test fun onlyMasksDenseBadgeRowsInTheAmountArea() {
        val w = 540
        val h = 900
        val pixels = IntArray(w*h) { 0xff16191c.toInt() }
        fun tile(x: Int, y: Int, color: Long) {
            for (r in y until y+23) for (c in x until x+24) {
                if (r-y !in 4..18 || c-x !in 4..19) pixels[r*w+c] = color.toInt()
            }
        }
        // Detached green name marker, warning glyphs, white text and a lone clock.
        tile(180,45,0xff55e5a3)
        repeat(4) {
            tile(248+it*30,116,0xffef7089)
            tile(370+it*33,164,0xffdeeaff)
        }
        tile(450,277,0xff24dddc)
        val colors = listOf(0xfff8a624,0xff6adebe,0xff08acfe,0xffe869c4)
        repeat(2) { row ->
            repeat(4) { tile(371+it*36,350+row*36,colors[it]) }
        }
        val boxes = OrderBadges.detect(pixels,w,h)
        assertEquals(8,boxes.size)
        assertTrue(boxes.all { it.left>=371 && it.top>=350 && it.bottom<=410 })
    }
}
