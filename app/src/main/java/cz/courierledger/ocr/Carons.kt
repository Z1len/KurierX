package cz.courierledger.ocr

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A Czech lowercase ť/ď has a small detached high stroke beside the stem.
 * Only change an OCR character when that stroke and its stem are both visible.
 * No names, word lists or recognition results are retained. */
internal object Carons {
    // Relative advances only locate a search area if ML Kit omitted symbol boxes.
    private fun advance(c: Char) = when {
        c in "iíìîïjltfrľĺŕ" -> .405
        c in "MwmW" -> 1.03
        c.isUpperCase() -> .78
        else -> .63
    }

    fun restore(bitmap: Bitmap, word: OcrLine, symbols: List<OcrLine>): String {
        val text = word.text
        if (text.length !in 2..40 || text.none { it == 't' || it == 'd' } ||
            text.any { !it.isLetter() && it !in "-'’" } || bitmap.isRecycled ||
            bitmap.config == Bitmap.Config.HARDWARE) return text
        val unit = (word.right - word.left) / text.sumOf { advance(it) }
        if (unit !in 11.0..140.0 || word.height < unit*.55 || word.height > unit*4) return text
        val pad = ceil(unit*.35).toInt()
        val left = (word.left-pad).coerceAtLeast(0)
        val top = (word.top-pad).coerceAtLeast(0)
        val width = (word.right+pad).coerceAtMost(bitmap.width) - left
        val height = (word.bottom+pad).coerceAtMost(bitmap.height) - top
        if (width <= 0 || height <= 0 || width.toLong()*height > 320_000) return text
        val pixels = IntArray(width*height)
        bitmap.getPixels(pixels,0,width,left,top,width,height)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val p = pixels[i]
            val v = (77*((p ushr 16) and 255) + 150*((p ushr 8) and 255) + 29*(p and 255)) ushr 8
            pixels[i] = v
            hist[v]++
        }
        fun percentile(percentage: Int): Int {
            var n = pixels.size * percentage / 100
            for (v in hist.indices) {
                n -= hist[v]
                if (n < 0) return v
            }
            return 255
        }
        val background = percentile(18)
        val range = percentile(96)-background
        if (range < 90 || background > 130) return text
        val patch = PatchPixels(pixels,width,height,background,range,unit)
        var x = (word.left-left).toDouble()
        val result = text.toCharArray()
        for ((i,c) in text.withIndex()) {
            val step = advance(c)*unit
            // When the next glyph has its own dot, an apparent small stroke
            // may belong to that glyph. Leave these ambiguous pairs unchanged.
            if ((c == 't' || c == 'd') && (i == text.lastIndex || text[i+1] !in "ijÿïëüöä")) {
                val estimate = x + step * (if (c == 't') .46 else .79)
                val symbol = symbols.getOrNull(i)?.takeIf {
                    symbols.size == text.length && it.text == c.toString() &&
                        it.centerX in word.left..word.right && it.right > it.left
                }
                val measured = symbol?.let {
                    it.left-left + (it.right-it.left) * (if (c == 't') .45 else .76)
                }
                val stem = if (measured == null) estimate else measured*.75 + estimate*.25
                val mid = (symbol?.centerY ?: word.centerY)-top
                if (patch.stroke(stem,word.top-top,mid,c == 't')) result[i] = if (c == 't') 'ť' else 'ď'
            }
            x += step
        }
        return result.concatToString()
    }

    private class PatchPixels(
        val pixels: IntArray, val width: Int, val height: Int,
        val background: Int, val range: Int, val unit: Double
    ) {
        private val seen = ByteArray(pixels.size)
        private val queue = IntArray(pixels.size)
        private var pass = 0

        /** At least two thresholds must resolve the same narrow, isolated component.
         * This rejects single-level compression noise and most accents on neighbours. */
        fun stroke(stem: Double, top: Int, mid: Int, isT: Boolean): Boolean {
            val l = (stem-unit*.45).toInt().coerceAtLeast(0)
            val r = ceil(stem+unit*.83).toInt().coerceAtMost(width-1)
            val prior = mutableListOf<Pair<Double,Double>>()
            for (contrast in intArrayOf(56,60,64,68,72,76)) {
                val stamp = (++pass).toByte()
                val threshold = background+range*contrast/100
                val hits = mutableListOf<Pair<Double,Double>>()
                for (y in 0..mid.coerceAtMost(height-1)) for (x in l..r) {
                    val index = y*width+x
                    if (seen[index] == stamp || pixels[index] <= threshold) continue
                    var count = 0
                    fun enqueue(i: Int) {
                        if (seen[i] != stamp && pixels[i] > threshold) {
                            seen[i] = stamp
                            queue[count++] = i
                        }
                    }
                    enqueue(index)
                    var k = 0
                    var minX = x
                    var maxX = x
                    var maxY = y
                    while (k < count) {
                        val j = queue[k++]
                        val a = j%width
                        val b = j/width
                        minX = minOf(minX,a)
                        maxX = maxOf(maxX,a)
                        maxY = maxOf(maxY,b)
                        if (a > l) enqueue(j-1)
                        if (a < r) enqueue(j+1)
                        if (b > 0) enqueue(j-width)
                        if (b+1 < height) enqueue(j+width)
                    }
                    if (minX <= l || maxX >= r || y == 0 || maxY == height-1) continue
                    val w = maxX-minX+1
                    val h = maxY-y+1
                    if (h/unit !in 0.115..0.365 || w/unit !in 0.042..0.22 ||
                        w > h*.95 || count < w*h*.47) continue
                    val cx = (maxX+minX)*.5
                    val cy = (maxY+y)*.5
                    if (abs(cx-stem-.205*unit) >= .245*unit ||
                        cy < top-.15*unit || cy > mid-.08*unit) continue
                    if (!hasStem(cx,cy,isT)) continue
                    if (prior.any { abs(it.first-cx)<.09*unit && abs(it.second-cy)<.09*unit }) return true
                    hits.add(cx to cy)
                }
                prior.addAll(hits)
            }
            return false
        }

        // Verify a continuous stem to the left, dark gap below the stroke and
        // either a lower t crossbar or a d ascender. A dot over i has no gap.
        private fun hasStem(cx: Double, cy: Double, isT: Boolean): Boolean {
            for (dx in doubleArrayOf(.18,.21,.24,.27)) for (slope in doubleArrayOf(0.0,-.17,.17)) {
                fun sample(x: Double,y: Double): Double {
                    val u = (cx+(x-dx-y*slope)*unit).roundToInt()
                    val v = (cy+(y+(x-dx)*slope)*unit).roundToInt()
                    if (u !in 0 until width || v !in 0 until height) return 0.0
                    return (pixels[v*width+u]-background).toDouble()/range
                }
                val stem = doubleArrayOf(.14,.23,.33,.41,.50,.59,.65).map { sample(0.0,it) }
                if (stem.any { it<.46 } || stem.average()<.78) continue
                if ((sample(dx,.40)+sample(dx,.47)+sample(dx,.54))/3>.54) continue
                if (isT) {
                    if (sample(0.0,-.08)>.5) continue
                    if (doubleArrayOf(.21,.255,.30,.34).none {
                        (sample(.126,it)+sample(-.126,it))*.5>=.64
                    }) continue
                } else if (sample(0.0,.01)<.64) continue
                return true
            }
            return false
        }
    }
}
