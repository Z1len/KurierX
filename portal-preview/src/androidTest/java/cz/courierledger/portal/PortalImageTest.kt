package cz.courierledger.portal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Runs the project's actual bundled OCR on fake statistics. No portal login or projection needed. */
@RunWith(AndroidJUnit4::class)
class PortalImageTest {
    @Test fun smallColoredCalendarSecondPassKeepsDatesAndDoesNotInventFreeDays() {
        // Dense synthetic calendar on a compact device. August 2026 starts on Saturday.
        val bitmap = Bitmap.createBitmap(756, 1450, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        fun label(value: String, x: Float, y: Float, size: Float, color: Int = Color.BLACK) {
            ink.textSize = size
            ink.color = color
            canvas.drawText(value, x, y, ink)
        }
        label("Plánování bloků", 378f, 180f, 32f)
        label("Srpen 2026", 378f, 274f, 38f)
        listOf("PON", "ÚTE", "STŘ", "ČTV", "PÁT", "SOB", "NED").forEachIndexed { column, day ->
            label(day, 72f + column * 102f, 337f, 24f)
        }
        val colors = listOf(Color.rgb(65,186,131), Color.rgb(190,0,35), Color.rgb(214,190,20))
        val expected = mutableListOf<PortalPlan.Block>()
        for (day in 1..31) {
            val x = 72f + (day + 4) % 7 * 102f
            val top = 360f + (day + 4) / 7 * 108f
            val free = day % 3 == 0
            val dark = day % 3 == 1
            val color = if (dark) Color.WHITE else Color.rgb(34, 47, 42)
            val index = if (dark) 1 else if (day % 2 == 0) 0 else 2
            ink.color = if (free) Color.WHITE else colors[index]
            canvas.drawRect(x - 50f, top, x + 50f, top + 106f, ink)
            label(day.toString(), x, top + 32f, 30f, if (free) Color.BLACK else color)
            if (free) continue
            val warehouse = if (dark) "CH" else "L"
            val time = if (dark) "8:00" else "7:30"
            val rings = if (dark) 4 else 3
            label("$warehouse$time-", x + 3f, top + 69f, 19f, color)
            label("${rings}k", x, top + 95f, 20f, color)
            expected += PortalPlan.Block(LocalDate.of(2026, 8, day), if (dark) 480 else 450, rings, warehouse)
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            fun read(b: Bitmap) = Tasks.await(recognizer.process(InputImage.fromBitmap(b, 0)), 45, TimeUnit.SECONDS)
            val full = read(bitmap)
            val crop = checkNotNull(PortalCalendarFrame.prepare(bitmap, full)) { full.text }
            try {
                val detail = read(crop.bitmap)
                val first = PortalLayout.plan(full)
                val second = crop.read(detail)
                val actual = (first + second).distinct()
                val message = "KX calendar small original=${first.size} detail=${second.size} combined=${actual.size} expected=${expected.size}"
                android.util.Log.i("KXCalendar", message)
                assertEquals("$message, unexpected dates or times: ${actual.filterNot { it in expected }.map { it.date }}",
                    emptyList<PortalPlan.Block>(), actual.filterNot { it in expected })
                check(second.isNotEmpty() && actual.size >= 16) { "$message, OCR = ${detail.text}" }
            } finally { crop.bitmap.recycle() }
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    @Test fun plannedBlocksFromCzechMonthGrid() {
        // A fixed synthetic month. July starts on Tuesday and must not be read as June.
        val bitmap = Bitmap.createBitmap(1640, 1420, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 29, 34)
            textAlign = Paint.Align.CENTER
        }
        fun label(value: String, x: Float, y: Float, size: Float) {
            ink.textSize = size
            canvas.drawText(value, x, y, ink)
        }
        label("Plánování bloků", 820f, 68f, 46f)
        fill.color = Color.rgb(230, 235, 239)
        canvas.drawRoundRect(64f, 94f, 1576f, 184f, 18f, 18f, fill)
        label("Červenec 2025", 820f, 157f, 54f)
        listOf("PON", "ÚTE", "STŘ", "ČTV", "PÁT", "SOB", "NED").forEachIndexed { column, day ->
            label(day, 172f + column * 216f, 249f, 40f)
        }
        val shifts = mapOf(15 to ("CH9:15-" to "4k"), 24 to ("L7:45-" to "2k"))
        for (day in 1..31) {
            val x = 172f + day % 7 * 216f
            val top = 280f + day / 7 * 220f
            val shift = shifts[day]
            fill.color = if (shift == null) Color.rgb(244, 246, 248) else Color.rgb(167, 224, 193)
            canvas.drawRoundRect(x - 106f, top, x + 106f, top + 216f, 8f, 8f, fill)
            label(day.toString(), x, top + 59f, 50f)
            if (shift != null) {
                label(shift.first, x, top + 129f, 43f)
                label(shift.second, x, top + 188f, 43f)
            }
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val text = Tasks.await(recognizer.process(image), 45, TimeUnit.SECONDS)
            val actual = PortalLayout.plan(text)
            val expected = listOf(
                PortalPlan.Block(LocalDate.of(2025, 7, 15), 555, 4, "CH"),
                PortalPlan.Block(LocalDate.of(2025, 7, 24), 465, 2, "L")
            )
            val detected = actual.joinToString { "${it.date} ${it.warehouse} ${it.startMinutes}min ${it.rings}k" }
            val words = text.textBlocks.flatMap { it.lines }.flatMap { it.elements }
                .joinToString { "${it.text}@${it.boundingBox?.toShortString()}" }
            assertEquals("Detected [$detected]. Synthetic calendar OCR [$words]", expected, actual)
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    @Test fun dashboardMenuScrolledPaymentSummaryAndBack() {
        val bitmap = Bitmap.createBitmap(1080, 760, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val orders = mapOf("orders_month" to "328")
        val payments = mapOf("penalties" to "-200 Kč", "bonuses" to "1500 Kč")
        var readings = emptyMap<String, PortalReview.Reading>()
        fun line(text: String, x: Int, y: Int, size: Int = 42) {
            paint.textSize = size.toFloat()
            canvas.drawText(text, x.toFloat(), y.toFloat(), paint)
        }
        fun dashboard() {
            line("Přehled", 50, 105, 56)
            line("328", 210, 235, 56)
            line("Objednávky tento měsíc", 78, 303, 30)
        }
        fun summary(offset: Int) {
            line("Pokuty celkem", 78, 360 - offset)
            line("-200 CZK", 790, 360 - offset)
            line("Bonusy celkem", 78, 510 - offset)
            line("1500 CZK", 790, 510 - offset)
        }
        fun frame(at: Long, expected: Map<String, String>, draw: () -> Unit) {
            canvas.drawColor(Color.WHITE)
            draw()
            val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS)
            val fields = PortalLayout.read(text)
            assertEquals("Frame at $at", expected, fields)
            readings = PortalReview.observe(readings, fields, at)
        }
        try {
            frame(1000L, orders) { dashboard() }
            frame(2000L, emptyMap()) {
                dashboard()
                // Open drawer obscures the dashboard figures. Menu items carry no amounts.
                canvas.drawRect(0f, 0f, 720f, 760f, Paint().apply { color = Color.LTGRAY })
                for (y in listOf(68, 84, 100)) canvas.drawRect(56f, y.toFloat(), 111f, y + 6f, paint)
                line("Přehled", 78, 230)
                line("Pokuty", 78, 350)
                line("Bonusy", 78, 470)
            }
            assertEquals(orders, readings.mapValues { it.value.value })
            frame(3000L, payments) { summary(0) }
            frame(4000L, payments) { summary(160) }
            frame(5000L, orders) { dashboard() }
            assertEquals(orders + payments, readings.mapValues { it.value.value })
            for (key in payments.keys) {
                assertEquals(4000L, readings.getValue(key).at)
                assertFalse(readings.getValue(key).changed)
            }
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    @Test fun greenDashboardTilesWithCaptionsBelowValues() {
        val bitmap = Bitmap.createBitmap(1080, 760, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(36, 104, 28) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }
        fun tile(top: Float, value: String, caption: String) {
            canvas.drawRoundRect(40f, top, 1040f, top + 320f, 32f, 32f, background)
            text.textSize = 112f
            canvas.drawText(value, 540f, top + 158f, text)
            text.textSize = 48f
            canvas.drawText(caption, 540f, top + 250f, text)
        }
        tile(40f, "+3.0", "Průběžná karma")
        tile(400f, "7 625 Kč", "Spropitné")
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 45, TimeUnit.SECONDS)
            assertEquals(mapOf("karma" to "3", "tips" to "7625 Kč"), PortalLayout.read(result))
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    @Test fun dashboardAndPayments() {
        val bitmap = Bitmap.createBitmap(1080, 1000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        fun line(text: String, x: Int, y: Int, size: Int) {
            p.textSize = size.toFloat()
            canvas.drawText(text, x.toFloat(), y.toFloat(), p)
        }
        line("Přehled", 50, 105, 56)
        line("328", 210, 235, 56)
        line("4216", 692, 235, 56)
        line("Objednávky tento měsíc", 78, 303, 30)
        line("Objednávky celkem", 623, 303, 30)
        line("+1.5", 192, 430, 56)
        line("4.85", 696, 430, 56)
        line("Karma", 207, 493, 30)
        line("Zákaznické hodnocení", 611, 493, 30)
        line("Bonusy", 78, 626, 35)
        line("1500 CZK", 803, 626, 35)
        line("Pokuty", 78, 725, 35)
        line("-200 CZK", 812, 725, 35)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 45, TimeUnit.SECONDS)
            val actual = PortalLayout.read(text)
            val expected = mapOf("orders_month" to "328", "orders_total" to "4216",
                "karma" to "1,5", "rating" to "4,85", "bonuses" to "1500 Kč", "penalties" to "-200 Kč")
            assertEquals(expected, actual)
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }
}
