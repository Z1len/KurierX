package cz.courierledger.portal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import java.time.YearMonth

/** Optional second pass over an identified month only. Never read balances from this image. */
internal class PortalCalendarFrame private constructor(val month: YearMonth, val bitmap: Bitmap) {
    fun read(text: Text): List<PortalPlan.Block> =
        PortalLayout.plan(text).filter { YearMonth.from(it.date) == month }

    companion object {
        private val year = Regex("""\b20\d\d\b""")

        fun prepare(source: Bitmap, layout: Text): PortalCalendarFrame? {
            val width = source.width
            if (width < 320 || width > 1536 || source.height < width / 2) return null
            val lines = layout.textBlocks.flatMap { it.lines }
            val candidates = lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                if (!year.containsMatchIn(line.text)) return@mapNotNull null
                // A navigation chevron may share the title line. ML Kit can also split
                // month and year into separate elements or separate lines at the same Y.
                val title = lines.filter { other ->
                    val r = other.boundingBox
                    r != null && kotlin.math.abs(r.centerY() - box.centerY()) < box.height() / 2
                }.sortedBy { it.boundingBox?.left }.joinToString(" ") { it.text }
                val month = PortalPlan.monthTitle(title) ?: return@mapNotNull null
                month to box.centerY()
            }.distinct()
            val (month, y) = candidates.singleOrNull() ?: return null
            val top = maxOf(0, y - width / 12)
            val bottom = minOf(source.height, y + width * 5 / 4)
            if (bottom - top < width / 3) return null
            val w = 1536
            val h = (bottom - top) * w / width
            // The green channel separates dark text on green/yellow from pale text on red.
            val ink = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(floatArrayOf(
                    0f,1.75f,0f,0f,-85f,
                    0f,1.75f,0f,0f,-85f,
                    0f,1.75f,0f,0f,-85f,
                    0f,0f,0f,1f,0f
                ))
            }
            val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(output).drawBitmap(source, Rect(0, top, width, bottom), Rect(0, 0, w, h), ink)
            return PortalCalendarFrame(month, output)
        }
    }
}
