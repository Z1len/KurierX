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
import java.util.concurrent.TimeUnit

/** Runs the project's actual bundled OCR on fake statistics. No portal login or projection needed. */
@RunWith(AndroidJUnit4::class)
class PortalImageTest {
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
