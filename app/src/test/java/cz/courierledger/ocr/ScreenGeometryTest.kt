package cz.courierledger.ocr

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class ScreenGeometryTest {
    private val w=280
    private val h=440
    private fun rows(slope:Double,trend:Double):IntArray {
        val luma=IntArray(w*h){20}
        for(base in 42 until h-38 step 21) for(x in 32 until w-28) {
            if(x%7<3 || x in 120..139) continue
            val y=base+((x-w/2)*(slope+trend*(base-h/2)/w)).roundToInt()
            for(v in y..y+5) if(v in 0 until h) luma[v*w+x]=245
        }
        return luma
    }
    @Test fun linesRotateInBothDirectionsAndSetVisibleBounds() {
        for(a in listOf(.17,-.17)) {
            val fit=ScreenGeometry.detect(rows(a,0.0),w,h)
            assertEquals(a,fit.slope,.03)
            assertTrue(fit.bounds.left in 1..31 && fit.bounds.right in 251 until w)
            assertTrue(fit.glare.isEmpty())
        }
    }
    @Test fun perspectiveHasOppositeSlopesAcrossTheImage() {
        for(k in listOf(.18,-.18)) {
            val fit=ScreenGeometry.detect(rows(0.0,k),w,h)
            assertEquals(k,fit.keystone,.05)
        }
    }
    @Test fun localHighlightIsDetectedBesideText() {
        val a=rows(0.0,0.0)
        for(y in 120..165) for(x in 75..120) a[y*w+x]=255
        val fit=ScreenGeometry.detect(a,w,h)
        assertTrue(fit.glare.any{95 in it.left..it.right && 135 in it.top..it.bottom})
        assertEquals(0.0,ScreenGeometry.detect(IntArray(w*h),w,h).slope,0.0)
    }
    @Test fun rejectedOrTinyCropsLeaveTheOriginalFrameIntact() {
        val original = "main"
        assertEquals(original, cropAttempt<String>(80, 31) { error("tiny crop") } ?: original)
        assertEquals(original, cropAttempt<String>(31, 120) { error("tiny crop") } ?: original)
        assertEquals(original, cropAttempt<String>(100, 40) { throw IllegalArgumentException() } ?: original)
        assertEquals(original, cropAttempt<String>(100, 40) {
            throw java.util.concurrent.ExecutionException(Exception())
        } ?: original)
        assertEquals("retry", cropAttempt(160, 32) { "retry" })
    }
    @Test(expected = InterruptedException::class)
    fun interruptedWorkerDoesNotRunMoreRetries() {
        cropAttempt<String>(160, 32) { throw InterruptedException() }
    }
    @Test fun anUnusualMinuteNeedsTwoIndependentReadsOfThatRow() {
        val row = "16:35 – 17:36"
        val other = "16:35-17:35"
        val all = listOf(other, row, "16:35 - 17:35")
        assertEquals(row, MinuteCheck.verify(row, all) { row })
        assertEquals(row, MinuteCheck.verify(row, all) { if (it < 3f) other else row })
        assertEquals(row, MinuteCheck.verify(row, all) { null })
        assertEquals(other, MinuteCheck.verify(row, all) { other })
        assertEquals(row, MinuteCheck.verify(row, listOf(other, row)) { error("one other row") })
        val differentHour = "17:35 – 17:36"
        assertEquals(row, MinuteCheck.verify(row, listOf(differentHour, row, differentHour)) { error("hour") })
    }
}
