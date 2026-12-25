package cz.courierledger.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import cz.courierledger.trips.FrameReader
import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.RouteCheck
import kotlin.math.*

/** Only the overlay boxes use preview coordinates. Parsing uses rectified coordinates. */
internal data class ScreenRead(
    val text:OcrText, val cards:List<LocatedCard>, val count:Int?,
    val countBox:OcrLine?, val glare:List<Patch>, val surface:Surface,
    val retries:Int
)

/** Runs on the single camera worker, never on the main thread. All images stay in memory. */
internal class ScreenReader(private val recognizer:TextRecognizer) {
    private val filtering=Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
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

    private fun recognize(bitmap:Bitmap):OcrText {
        val result=Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap,0)))
        val lines=ArrayList<OcrLine>()
        val words=ArrayList<OcrLine>()
        for(block in result.textBlocks) for(line in block.lines) {
            val box=line.boundingBox ?: continue
            lines.add(OcrLine(line.text,box.left,box.top,box.right,box.bottom,line.confidence.takeIf{it>0f}))
            for(word in line.elements) {
                val r=word.boundingBox ?: continue
                words.add(OcrLine(word.text,r.left,r.top,r.right,r.bottom,word.confidence.takeIf{it>0f}))
            }
        }
        val mean=lines.mapNotNull{it.confidence}.average()
        return OcrText(result.text,if(mean.isNaN()) .7 else mean,lines,words)
    }

    // Re-read a single troubled region at a larger text size. Never introduce
    // a second copy of an order from that same image into the temporal votes.
    private fun region(bitmap:Bitmap,top:Int,bottom:Int):OcrText? {
        val t=top.coerceIn(0,bitmap.height)
        val b=bottom.coerceIn(t,bitmap.height)
        if(b-t<40) return null
        val scale=(1260f/bitmap.width).coerceIn(.9f,1.8f)
        val result=Bitmap.createBitmap((bitmap.width*scale).roundToInt(),((b-t)*scale).roundToInt(),Bitmap.Config.ARGB_8888)
        try {
            Canvas(result).apply {
                scale(scale,scale)
                drawBitmap(bitmap,0f,-t.toFloat(),filtering)
            }
            val raw=recognize(result)
            fun restore(r:OcrLine)=r.copy(left=(r.left/scale).roundToInt(),right=(r.right/scale).roundToInt(),
                top=t+(r.top/scale).roundToInt(),bottom=t+(r.bottom/scale).roundToInt())
            return raw.copy(lines=raw.lines.map(::restore),elements=raw.elements.map(::restore))
        } finally { result.recycle() }
    }

    fun read(source:Bitmap, wantList:Boolean, history:Boolean=false, startedAt:Long=0L,
             wantCounter:Boolean=!wantList):ScreenRead {
        val geometry=measure(source)
        val sheet=rectify(source,geometry)
        try {
            val bitmap=sheet.bitmap
            val raw=recognize(bitmap)
            var counter=if(wantCounter) RouteCheck.expected(raw) else null
            var countFrame=raw
            var retries=0
            if(wantCounter && counter==null) {
                val header=raw.lines.filter{dashboard.containsMatchIn(it.text)}
                if(header.size>=2) {
                    val top=header.minOf{it.top-it.height*2}
                    val bottom=header.maxOf{it.bottom+it.height*4}
                    val retry=region(bitmap,top,bottom)
                    retries++
                    if(retry!=null) {
                        counter=RouteCheck.expected(retry)
                        if(counter!=null) countFrame=retry
                    }
                }
            }
            val found=if(wantList) FrameReader.locate(raw,history,startedAt).toMutableList() else mutableListOf()
            // Time windows delimit adjacent customer cards. Do not retry a bottom
            // crop just because the bags line is entirely outside the viewfinder.
            if(wantList && !history) {
                val boundaries=raw.lines.filter{clock.containsMatchIn(it.text)}.sortedBy{it.centerY}
                    .map{(it.top-it.height*2).coerceAtLeast(0)}.distinct()
                for((i,top) in boundaries.withIndex()) {
                    if(retries>=2) break
                    val bottom=boundaries.getOrNull(i+1)?:bitmap.height
                    val zone=raw.lines.filter{it.centerY in top until bottom}
                    val old=found.filter{it.box.centerY in top until bottom}
                    if(old.size>1 || zone.size<3) continue
                    val before=old.singleOrNull()
                    if(before!=null && before.card.fullName.isNotBlank() &&
                        (before.card.bags>=0 || zone.none{it.text.contains("A(",true) || it.text.contains("Tašk",true)})) continue
                    if(before==null && zone.none { addressNumber.containsMatchIn(it.text) || it.text.contains("Tašk",true) }) continue
                    if(bottom-top>bitmap.height*.81 && boundaries.size==1) continue
                    val part=region(bitmap,top,bottom) ?: continue
                    retries++
                    val better=FrameReader.locate(part,false,startedAt).singleOrNull() ?: continue
                    if(better.box.centerY !in top until bottom) continue
                    if(before==null) {
                        if(better.card.fullName.isNotBlank() || better.card.bags>=0) found.add(better)
                    } else if(before.card.key==better.card.key) {
                        val a=before.card
                        val b=better.card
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
            return ScreenRead(raw,cards,counter,box,geometry.glare.map{patch(it,geometry,source)},geometry,retries)
        } finally { if(sheet.bitmap!==source) sheet.bitmap.recycle() }
    }
}
