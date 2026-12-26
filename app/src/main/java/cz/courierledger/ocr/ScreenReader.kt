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
    private val addressNumber=Regex("""\p{L}.*\s+\d{1,5}(?:/\d{1,5})?\s*,""")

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

    private val maybePerson=Regex("""[\p{Lu}][\p{L}’'\-]+(?:\s+[\p{Lu}][\p{L}’'\-]+){1,5}""")
    private val unusualAccent=Regex("""[äëïöüÿėèêâô]""",RegexOption.IGNORE_CASE)

    private fun recognize(bitmap:Bitmap,originalFrame:Bitmap=bitmap, sheet:Sheet?=null):OcrText {
        val result=Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap,0)))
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

    private fun verifySpelling(bitmap:Bitmap,raw:OcrText):OcrText {
        val addresses=raw.lines.filter{addressNumber.containsMatchIn(it.text) && it.text.contains(',')}
        val windows=raw.lines.map { it.text }.filter { clock.matches(it) }
        var budget=3
        val corrected=raw.lines.map { line ->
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
            } else if (budget>=2 && maybePerson.matches(s) && unusualAccent.containsMatchIn(s)) {
                budget-=2
                val first=zoomLine(bitmap,line,1.8f)
                if(first!=null && oneChange(s,first) && maybePerson.matches(first) && first==zoomLine(bitmap,line,2.5f))
                    return@map line.copy(text=first)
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
        val geometry=measure(source)
        val sheet=rectify(source,geometry)
        try {
            val bitmap=sheet.bitmap
            val base=recognize(bitmap,source,sheet)
            val raw=if(wantList) verifySpelling(bitmap,base) else base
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
            val found=if(wantList) FrameReader.locate(raw,history,startedAt).toMutableList() else mutableListOf()
            // Time windows delimit adjacent customer cards. Do not retry a bottom
            // crop just because the bags line is entirely outside the viewfinder.
            if(wantList) {
                // Include the first visible order even if its window scrolled
                // off the top. In history only enrich already admitted orders.
                val boundaries=(listOf(0) + raw.lines.filter{clock.containsMatchIn(it.text)}
                    .map{(it.top-it.height*2).coerceAtLeast(0)}).distinct().sorted()
                for((i,top) in boundaries.withIndex()) {
                    if(retries>=2) break
                    val bottom=boundaries.getOrNull(i+1)?:bitmap.height
                    val zone=raw.lines.filter{it.centerY in top until bottom}
                    val old=found.filter{it.box.centerY in top until bottom}
                    if(old.size>1 || zone.size<3) continue
                    val before=old.singleOrNull()
                    if(history && before==null) continue
                    val missingTip = !history && before?.card?.suggestedTip == null &&
                        zone.any { it.text.contains("Dýš",true) || it.text.contains("Dys",true) }
                    if(before!=null && before.card.fullName.isNotBlank() && !missingTip &&
                        (before.card.bags>=0 || zone.none{it.text.contains("A(",true) || it.text.contains("Tašk",true)})) continue
                    if(before==null && zone.none { addressNumber.containsMatchIn(it.text) || it.text.contains("Tašk",true) }) continue
                    if(bottom-top>bitmap.height*.81 && boundaries.size==1) continue
                    val part=region(bitmap,top,bottom,before?.card?.fullName.isNullOrBlank()) ?: continue
                    retries++
                    val better=FrameReader.locate(part,history,startedAt).singleOrNull() ?: continue
                    if(better.box.centerY !in top until bottom) continue
                    if(before==null) {
                        if(better.card.fullName.isNotBlank() || better.card.bags>=0) found.add(better)
                    } else if(before.card.key==better.card.key) {
                        val a=before.card
                        val b=better.card
                        if(history && a.tip != b.tip) continue
                        if(a.fullName.isNotBlank() && b.fullName.isNotBlank() && a.fullName != b.fullName) continue
                        found[found.indexOf(before)]=before.copy(card=a.copy(
                            firstName=if(a.fullName.isBlank()) b.firstName else a.firstName,
                            lastName=if(a.fullName.isBlank()) b.lastName else a.lastName,
                            bags=if(a.bags<0) b.bags else a.bags,
                            window=a.window.ifBlank{b.window}, floor=a.floor.ifBlank{b.floor},
                            suggestedTip=a.suggestedTip?:b.suggestedTip))
                    }
                }
            }
            val cards=found.sortedBy{it.box.centerY}.map{it.copy(box=sheet.overlay(it.box))}
            val box=if(counter==null) null else countFrame.elements.filter{it.text.trim()==counter.toString()}
                .minByOrNull{it.left}?.let(sheet::overlay)
            return ScreenRead(raw,cards,counter,box,geometry.glare.map{patch(it,geometry,source)},geometry,retries,remainingKm)
        } finally { if(sheet.bitmap!==source) sheet.bitmap.recycle() }
    }
}
