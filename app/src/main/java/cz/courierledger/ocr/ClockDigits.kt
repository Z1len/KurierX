package cz.courierledger.ocr

import android.graphics.Bitmap

/** Conservative repair for a light numeral on a dark delivery-window row.
 * Never infer glyph positions from the string's length or a word rectangle. */
internal object ClockDigits {
    private const val TIME = """(?:[01]\d|2[0-3]):[0-5]\d"""
    private val interval = Regex("""\s*$TIME\s*[-–—]\s*$TIME\s*""")

    fun restore(bitmap: Bitmap, line: OcrLine, symbols: List<OcrLine>): String {
        val text = line.text
        if ('9' !in text || !interval.matches(text) || bitmap.isRecycled ||
            bitmap.config == Bitmap.Config.HARDWARE) return text
        val positions = text.indices.filter { text[it].isDigit() }
        val index = positions.indices.singleOrNull { text[positions[it]] == '9' } ?: return text
        // Only the units of the minutes. Do not silently change the hour.
        if (index != 3 && index != 7) return text
        val digits = symbols.filter { it.text.any(Char::isDigit) }
        if (digits.size != positions.size || digits.indices.any { i ->
                val d = digits[i]
                d.text.singleOrNull() != text[positions[i]] ||
                    d.centerX !in line.left until line.right || d.centerY !in line.top until line.bottom ||
                    i > 0 && digits[i - 1].centerX >= d.centerX
            }) return text
        val suspect = digits[index]
        if (!isRing(bitmap, suspect)) return text
        // At least one known zero in the same font and scale must pass too.
        if (digits.none { other ->
                other.text == "0" && other.height in suspect.height * 3 / 4..suspect.height * 5 / 4 &&
                    other.right - other.left in (suspect.right - suspect.left) * 3 / 4..(suspect.right - suspect.left) * 5 / 4 &&
                    isRing(bitmap, other)
            }) return text
        return text.replaceRange(positions[index], positions[index] + 1, "0")
    }

    private fun isRing(bitmap: Bitmap, glyph: OcrLine): Boolean {
        val w = glyph.right - glyph.left
        val h = glyph.height
        if (w !in 9..180 || h !in 13..250 || w.toDouble() / h !in 0.39..0.92 ||
            glyph.left < 0 || glyph.top < 0 || glyph.right > bitmap.width || glyph.bottom > bitmap.height) return false
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, glyph.left, glyph.top, w, h)
        for (i in px.indices) {
            val color = px[i]
            px[i] = (77 * (color shr 16 and 255) + 150 * (color shr 8 and 255) + 29 * (color and 255)) shr 8
        }
        // Robust local contrast. Disregard isolated highlights and compression noise.
        val sorted = px.sortedArray()
        val low = sorted[px.size / 12]
        val contrast = sorted[px.size * 11 / 12] - low
        if (contrast < 102) return false
        val dark = low + contrast * 43 / 100
        val light = low + contrast * 65 / 100
        fun ink(y: Int, start: Int, end: Int) = (start until end).count { x -> px[y * w + x] > light }
        val rows = (0 until h).filter { ink(it, 0, w) >= maxOf(2, w / 4) }
        if (rows.isEmpty()) return false
        val top = rows.first()
        val bottom = rows.last()
        val height = bottom - top + 1
        if (height < 12 || height * 100 < h * 62) return false
        val first = top + height / 4
        val last = bottom - height / 4
        // The hole must extend well below the bridge of a nine. Both side
        // strokes must persist for the full channel, which closes at both ends.
        val stroke = maxOf(1, w / 6)
        return (w / 3 until w * 68 / 100).any { x ->
            (first..last).all { y ->
                px[y * w + x] <= dark && ink(y, 0, x) >= stroke && ink(y, x + 1, w) >= stroke
            } && (top until first).any { px[it * w + x] > light } &&
                (last + 1..bottom).any { px[it * w + x] > light }
        }
    }
}
