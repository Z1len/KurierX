package cz.courierledger.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import cz.courierledger.trips.FrameReader
import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.RouteCheck
import java.util.concurrent.ExecutionException
import kotlin.math.*

/** A failed optional crop must never discard a readable full frame.
 * Let worker interruption and cancellation propagate normally. */
internal fun <T> cropAttempt(width: Int, height: Int, read: () -> T): T? {
    if (width < 32 || height < 32) return null
    return try { read() }
    catch (_: IllegalArgumentException) { null }
    catch (_: ExecutionException) { null }
}

/** Similar windows are common on a route. They can trigger a second look,
 * but only two new readings of the original row can change its minute. */
internal object MinuteCheck {
    private val format = Regex("""(?:[01]\d|2[0-3]):[0-5]\d\s*[-–—]\s*(?:[01]\d|2[0-3]):[0-5]\d""")
    private fun digits(s: String) = if (format.matches(s)) s.filter(Char::isDigit) else ""

    fun verify(text: String, windows: List<String>, read: (Float) -> String?): String {
        val source = digits(text)
        if (source.isEmpty()) return text
        val votes = windows.map(::digits).groupingBy { it }.eachCount()
        if (votes[source] != 1) return text
        val candidate = votes.filter { (value, n) ->
            n >= 2 && value.length == source.length &&
                source.indices.singleOrNull { source[it] != value[it] }?.let { it == 3 || it == 7 } == true
        }.keys.singleOrNull() ?: return text
        val first = read(2.2f) ?: return text
        if (digits(first) != candidate) return text
        val second = read(3.2f) ?: return text
        return if (digits(second) == candidate) first else text
    }
}

/** Only the overlay boxes use preview coordinates. Parsing uses rectified coordinates. */
internal data class ScreenRead(
    val text:OcrText, val cards:List<LocatedCard>, val count:Int?,
    val countBox:OcrLine?, val glare:List<Patch>, val surface:Surface,
    val retries:Int, val remainingKm:Double?
)

/** Runs on the single camera worker, never on the main thread. All images stay in memory. */
internal class ScreenReader(private val recognizer:TextRecognizer) {
    private val filtering=Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    // On dark screens the warning triangle and customer name are red.
    // Only the optional crop uses the red channel for better text contrast.
    private val warningText = Paint(filtering).apply {
        colorFilter = ColorMatrixColorFilter(floatArrayOf(
            1f,0f,0f,0f,0f,
            1f,0f,0f,0f,0f,
            1f,0f,0f,0f,0f,
            0f,0f,0f,1f,0f
        ))
    }
    private val clock=Regex("""\b\d\d?:\d\d\s*[-–—]\s*\d\d?:\d\d\b""")
    private val dashboard=Regex("""(?iu)sklad|teplota|odjet|odchylka|zak[aáeé]zek|zb[yýij]""")

    private fun measure(original:Bitmap):Surface {
        val scale=min(1.0,640.0/max(original.width,original.height))
        val small=Bitmap.createScaledBitmap(original,max(1,(original.width*scale).roundToInt()),
            max(1,(original.height*scale).roundToInt()),false)
        val w=small.width
        val h=small.height
        val y=IntArray(w*h)
        small.getPixels(y,0,w,0,0,w,h)
        if(small!==original) small.recycle()
        for(i in y.indices) {
            val p=y[i]
            y[i]=(77*((p ushr 16) and 255)+150*((p ushr 8) and 255)+29*(p and 255)) ushr 8
        }
        return ScreenGeometry.detect(y,w,h)
    }

    private class Sheet(val bitmap:Bitmap,val back:Matrix) {
        fun overlay(b:OcrLine):OcrLine {
            val r=RectF(b.left.toFloat(),b.top.toFloat(),b.right.toFloat(),b.bottom.toFloat())
            back.mapRect(r)
            return b.copy(left=r.left.roundToInt(),top=r.top.roundToInt(),right=r.right.roundToInt(),bottom=r.bottom.roundToInt())
        }
    }

    private fun patch(b:Patch,s:Surface,source:Bitmap):Patch {
        val x=source.width.toDouble()/s.width
        val y=source.height.toDouble()/s.height
        return Patch((b.left*x).roundToInt(),(b.top*y).roundToInt(),(b.right*x).roundToInt(),(b.bottom*y).roundToInt())
    }

    private fun rectify(source:Bitmap,s:Surface):Sheet {
        val w=source.width
        val h=source.height
        val bounds=patch(s.bounds,s,source)
        val tight=s.bands>=3 && bounds.right-bounds.left<w*.77 && bounds.bottom-bounds.top>h*.38
        val tilted=abs(s.slope)>.033 || abs(s.keystone)>.06
        if(!tight && !tilted) return Sheet(source,Matrix())
        // At the horizontal centre a baseline is y = y0 + (slope + k*y0)*x.
        // Inverting this relation rectifies the whole visible display, even if a corner is clipped.
        val m=if(tilted) s.slope.toFloat() else 0f
        val k=if(tilted) (s.keystone/w).toFloat() else 0f
        val transform=Matrix().apply {
            setValues(floatArrayOf(1f,m,0f,-m,1f,0f,k,0f,1f))
            preTranslate(-w/2f,-h/2f)
        }
        val crop=if(tight) RectF(bounds.left.toFloat(),bounds.top.toFloat(),bounds.right.toFloat(),bounds.bottom.toFloat())
            else RectF(0f,0f,w.toFloat(),h.toFloat())
        transform.mapRect(crop)
        val factor=min(1f,2240f/max(crop.width(),crop.height()))
        transform.postTranslate(-crop.left,-crop.top)
        transform.postScale(factor,factor)
        val back=Matrix()
        if(!transform.invert(back)) return Sheet(source,Matrix())
        val result=Bitmap.createBitmap(ceil(crop.width()*factor).toInt().coerceAtLeast(1),
            ceil(crop.height()*factor).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
        Canvas(result).apply { drawColor(Color.rgb(12,14,18)); drawBitmap(source,transform,filtering) }
        return Sheet(result,back)
    }

    // Look for groups of badges before ML Kit can merge them with a price
    // or a bag total. Draw only on a temporary sheet, never on a camera frame.
    private val cover=Paint().apply { color=Color.rgb(21,24,30) }
    private fun maskBadges(sheet:Sheet, source:Bitmap):Sheet {
        val bitmap=sheet.bitmap
        val scale=min(1f,960f/max(bitmap.width,bitmap.height))
        val w=max(1,(bitmap.width*scale).roundToInt())
        val h=max(1,(bitmap.height*scale).roundToInt())
        val sample=Bitmap.createScaledBitmap(bitmap,w,h,true)
        val pixels=IntArray(w*h)
        sample.getPixels(pixels,0,w,0,0,w,h)
        if(sample!==bitmap) sample.recycle()
        val icons=OrderBadges.detect(pixels,w,h)
        if(icons.isEmpty()) return sheet
        val clean=if(bitmap===source) bitmap.copy(Bitmap.Config.ARGB_8888,true) ?: return sheet else bitmap
        val canvas=Canvas(clean)
        val sx=bitmap.width.toFloat()/w
        val sy=bitmap.height.toFloat()/h
        for (icon in icons) {
            val pad=max(1f,icon.width()*.12f)
            canvas.drawRect((icon.left-pad)*sx,(icon.top-pad)*sy,
                (icon.right+pad)*sx,(icon.bottom+pad)*sy,cover)
        }
        return Sheet(clean,sheet.back)
    }

    private var nextRegion=0
    private var frameNumber=0
    // Cache only cosmetic spelling, never bags, addresses inferred from another
    // customer, or money. A stable screen must not pay for the same zoom again.
    private val spelling = object : LinkedHashMap<String,String>(64,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,String>?): Boolean = size > 96
    }
    private val maybePerson=Regex("""[\p{Lu}][\p{L}’'\-]+(?:\s+[\p{Lu}][\p{L}’'\-]+){1,5}""")
    private val unusualAccent=Regex("""[äëïöüÿėèêâô]""",RegexOption.IGNORE_CASE)

    // ML Kit reads a dark display more consistently as dark ink on a light
    // background. Sample the interior so a dark room alone cannot trigger it.
    private val lightPaper = Paint().apply {
        colorFilter = ColorMatrixColorFilter(floatArrayOf(
            -.8f,-.2f,0f,0f,255f,
            -.8f,-.2f,0f,0f,255f,
            -.8f,-.2f,0f,0f,255f,
            0f,0f,0f,1f,0f
        ))
    }

    // Sample the surroundings on the unrectified frame. A dark-themed phone
    // viewed in daylight should still follow the normal recognition path.
    private fun dimSurroundings(frame: Bitmap): Boolean {
        var dark = 0
        for (i in 1..16) {
            val x = frame.width * i / 17
            val y = frame.height * i / 17
            for (pixel in intArrayOf(frame.getPixel(x, 0), frame.getPixel(x, frame.height - 1),
                    frame.getPixel(0, y), frame.getPixel(frame.width - 1, y))) {
                if (max(Color.red(pixel), max(Color.green(pixel), Color.blue(pixel))) < 70) dark++
            }
        }
        return dark >= 52
    }

    private var lowLightFrame = false

    private fun darkDisplay(bitmap: Bitmap): Boolean {
        var dark = 0
        var bright = 0
        for (row in 1..16) for (column in 1..16) {
            val pixel = bitmap.getPixel(bitmap.width * column / 17, bitmap.height * row / 17)
            val intensity = max(Color.red(pixel), max(Color.green(pixel), Color.blue(pixel)))
            if (intensity < 90) dark++
            if (intensity > 165) bright++
        }
        return dark >= 170 && bright >= 4
    }

    private fun recognize(bitmap:Bitmap,originalFrame:Bitmap=bitmap, sheet:Sheet?=null):OcrText {
        val input = if (lowLightFrame && darkDisplay(bitmap)) {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(bitmap, 0f, 0f, lightPaper)
            }
        } else bitmap
        val result = try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(input, 0)))
        } finally {
            if (input !== bitmap) input.recycle()
        }
        val lines=ArrayList<OcrLine>()
        val words=ArrayList<OcrLine>()
        for(block in result.textBlocks) for(line in block.lines) {
            val box=line.boundingBox ?: continue
            val window=clock.matches(line.text)
            val name=maybePerson.matches(line.text)
            val symbols=mutableListOf<OcrLine>()
            var text=line.text
            for(word in line.elements) {
                val r=word.boundingBox ?: continue
                val original=OcrLine(word.text,r.left,r.top,r.right,r.bottom,word.confidence.takeIf{it>0f})
                val glyphs=if(window || name) word.symbols.mapNotNull { symbol ->
                    val g=symbol.boundingBox ?: return@mapNotNull null
                    OcrLine(symbol.text,g.left,g.top,g.right,g.bottom,null)
                } else emptyList()
                if(window) symbols.addAll(glyphs)
                if(name) {
                    var value=Carons.restore(bitmap,original,glyphs)
                    // Some versions split a detached accent into a very narrow symbol.
                    if(value==original.text && glyphs.isNotEmpty())
                        value=Carons.restore(bitmap,original,emptyList())
                    if(value==original.text && sheet!=null && bitmap!==originalFrame)
                        value=Carons.restore(originalFrame,sheet.overlay(original),glyphs.map(sheet::overlay))
                    if(value!=original.text) text=text.replaceFirst(original.text,value)
                    words.add(original.copy(text=value))
                } else words.add(original)
            }
            val row=OcrLine(text,box.left,box.top,box.right,box.bottom,line.confidence.takeIf{it>0f})
            lines.add(if(window) row.copy(text=ClockDigits.restore(bitmap,row,symbols)) else row)
        }
        val mean=lines.mapNotNull{it.confidence}.average()
        return OcrText(result.text,if(mean.isNaN()) .7 else mean,lines,words)
    }

    private fun oneChange(a:String,b:String):Boolean {
        if(a.length!=b.length || a.length<5) return false
        var n=0
        for(i in a.indices) if(a[i]!=b[i] && ++n>1) return false
        return n==1
    }

    private fun cropText(bitmap: Bitmap, x: Int, y: Int, width: Int, height: Int, scale: Float,
                         paint: Paint = filtering): OcrText? {
        val w = (width * scale).roundToInt()
        val h = (height * scale).roundToInt()
        return cropAttempt(w, h) {
            val crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                Canvas(crop).apply {
                    scale(scale, scale)
                    drawBitmap(bitmap, -x.toFloat(), -y.toFloat(), paint)
                }
                recognize(crop)
            } finally { crop.recycle() }
        }
    }

    private fun zoomLine(bitmap:Bitmap,row:OcrLine,factor:Float):String? {
        val x=(row.left-row.height/2).coerceAtLeast(0)
        val y=(row.top-row.height/3).coerceAtLeast(0)
        val width=min(bitmap.width,row.right+row.height/2)-x
        val height=min(bitmap.height,row.bottom+row.height/3)-y
        if(width<12 || height<8 || height>width || width*height>450000) return null
        val scale=factor.coerceAtMost(1450f/width)
        return cropText(bitmap,x,y,width,height,scale)?.lines?.maxByOrNull { it.text.length }?.text
    }

    private fun verifySpelling(bitmap:Bitmap,raw:OcrText,allowRetry:Boolean):OcrText {
        val addresses=raw.lines.filter{CardRecovery.addressNumber.containsMatchIn(it.text)}
        val windows=raw.lines.map { it.text }.filter { clock.matches(it) }
        var budget=if(allowRetry) 2 else 0
        val corrected=raw.lines.map { line ->
            spelling[line.text]?.let { return@map line.copy(text=it) }
            if(budget==0) return@map line
            val s=line.text
            if(line in addresses) {
                val street=s.takeWhile{ !it.isDigit() }.trim()
                val alternate=addresses.mapNotNull{ other ->
                    if(other===line || other.text.substringAfter(',')!=s.substringAfter(',')) return@mapNotNull null
                    val name=other.text.takeWhile{!it.isDigit()}.trim()
                    if(name.count{it.code>127}>street.count{it.code>127} && oneChange(street,name)) name else null
                }.distinct().singleOrNull() ?: return@map line
                for(scale in listOf(1.7f,2.4f)) {
                    if(budget==0) break
                    budget--
                    val reread=zoomLine(bitmap,line,scale) ?: continue
                    if(reread.startsWith("$alternate ")) return@map line.copy(text=alternate+s.substring(street.length))
                }
            } else if (budget>=2 && windows.size>=3 && clock.matches(s)) {
                val checked=MinuteCheck.verify(s,windows) { scale ->
                    budget--
                    zoomLine(bitmap,line,scale)
                }
                if(checked!=s) return@map line.copy(text=checked)
            } else if (budget>=2 && maybePerson.matches(s) && unusualAccent.containsMatchIn(s) && s !in spelling) {
                budget-=2
                val first=zoomLine(bitmap,line,1.8f)
                if(first!=null && oneChange(s,first) && maybePerson.matches(first) && first==zoomLine(bitmap,line,2.5f)) {
                    spelling[s]=first
                    return@map line.copy(text=first)
                }
                spelling[s]=s
            }
            line
        }
        return raw.copy(lines=corrected)
    }

    // Re-read a single troubled region at a larger text size. Never introduce
    // a second copy of an order from that same image into the temporal votes.
    private fun region(bitmap:Bitmap,top:Int,bottom:Int,recoverName:Boolean=false):OcrText? {
        val t=top.coerceIn(0,bitmap.height)
        val b=bottom.coerceIn(t,bitmap.height)
        if(b-t<40) return null
        val scale=(1260f/bitmap.width).coerceIn(.9f,1.8f)
        val raw=cropText(bitmap,0,t,bitmap.width,b-t,scale,if(recoverName) warningText else filtering) ?: return null
        fun restore(r:OcrLine)=r.copy(left=(r.left/scale).roundToInt(),right=(r.right/scale).roundToInt(),
            top=t+(r.top/scale).roundToInt(),bottom=t+(r.bottom/scale).roundToInt())
        return raw.copy(lines=raw.lines.map(::restore),elements=raw.elements.map(::restore))
    }

    fun read(source:Bitmap, wantList:Boolean, history:Boolean=false, startedAt:Long=0L,
             wantCounter:Boolean=!wantList):ScreenRead {
        lowLightFrame = wantList && dimSurroundings(source)
        val geometry=measure(source)
        val page=rectify(source,geometry)
        val sheet=if(wantList) maskBadges(page,source) else page
        try {
            val bitmap=sheet.bitmap
            val base=recognize(bitmap,source,sheet)
            frameNumber++
            // The first two independent full frames can confirm readable cards
            // immediately. Prioritise missing order fields over accent zooms.
            val initial=if(wantList) FrameReader.locate(base,history,startedAt,
                includeMissingTips=history) else emptyList()
            val missingFields=initial.isEmpty() || initial.any {
                it.card.bags < 0 || CardRecovery.needsName(it.card) ||
                    (if(history) it.card.tip else it.card.suggestedTip) == null
            }
            val spellingTurn=wantList && !missingFields && frameNumber % 6 == 0
            val raw=if(wantList) verifySpelling(bitmap,base,spellingTurn) else base
            var counter=if(wantCounter) RouteCheck.expected(raw) else null
            var remainingKm=if(wantCounter) RouteCheck.remainingKm(raw) else null
            var countFrame=raw
            var retries=0
            if(wantCounter && (counter==null || remainingKm==null)) {
                val header=raw.lines.filter{dashboard.containsMatchIn(it.text)}
                if(header.size>=2) {
                    val top=header.minOf{it.top-it.height*2}
                    val bottom=header.maxOf{it.bottom+it.height*4}
                    val retry=region(bitmap,top,bottom)
                    retries++
                    if(retry!=null) {
                        if(counter==null) {
                            counter=RouteCheck.expected(retry)
                            if(counter!=null) countFrame=retry
                        }
                        if(remainingKm==null) remainingKm=RouteCheck.remainingKm(retry)
                    }
                }
            }
            // Keep the address anchor of a history card whose Dýško was
            // unreadable. The full-frame time restriction is still applied.
            val anchors=if (raw.lines == base.lines) initial else FrameReader.locate(raw,history,startedAt,
                includeMissingTips=history)
            val found=anchors.toMutableList()
            // Interleave recovery with fresh full frames when several cards are already readable.
            val recoveryTurn = history || !lowLightFrame || anchors.size < 2 || frameNumber % 2 == 0
            if(wantList && recoveryTurn) {
                val regions=CardRecovery.regions(raw,anchors,bitmap.height,history)
                if (regions.isNotEmpty()) {
                    // Avoid starving a lower card behind two permanently clipped ones.
                    val start=nextRegion % regions.size
                    for(n in regions.indices) {
                        // One targeted crop per frame leaves room for the next
                        // independent vote. Rotate fairly past clipped cards.
                        if(retries>=1 || spellingTurn) break
                        val zone=regions[(start+n)%regions.size]
                        nextRegion=(start+n+1)%regions.size
                        val before=anchors.getOrNull(zone.index)
                        retries++
                        val part=region(bitmap,zone.top,zone.bottom,before?.card?.let(CardRecovery::needsName) ?: true) ?: continue
                        val read=FrameReader.locate(part,history,startedAt,
                            includeMissingTips=history).singleOrNull() ?: continue
                        val better=CardRecovery.combine(zone,before,read,history) ?: continue
                        if(before==null) found.add(better) else found[zone.index]=better
                    }
                }
            }
            val cards=found.filter { !history || it.card.tip!=null }.sortedBy{it.box.centerY}.map{it.copy(box=sheet.overlay(it.box), lowLight=lowLightFrame)}
            val box=if(counter==null) null else countFrame.elements.filter{it.text.trim()==counter.toString()}
                .minByOrNull{it.left}?.let(sheet::overlay)
            return ScreenRead(raw,cards,counter,box,geometry.glare.map{patch(it,geometry,source)},geometry,retries,remainingKm)
        } finally { if(sheet.bitmap!==source) sheet.bitmap.recycle() }
    }
}
