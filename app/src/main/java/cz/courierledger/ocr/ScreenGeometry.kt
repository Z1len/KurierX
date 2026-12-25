package cz.courierledger.ocr

import kotlin.math.*

/** Positions in the small, upright luminance image. */
internal data class Patch(val left:Int,val top:Int,val right:Int,val bottom:Int)
internal data class Surface(
    val width:Int, val height:Int, val slope:Double, val keystone:Double,
    val bounds:Patch, val glare:List<Patch>, val bands:Int
)

/**
 * The display can fill the viewfinder, i.e. its bezel need not be visible.
 * Measure the envelope of the lit rows and the direction in which character
 * edges line up. The change in slope from top to bottom estimates perspective.
 * An isolated light or a single line must not rotate the entire frame.
 */
internal object ScreenGeometry {
    private data class Band(val y:Double,val tilt:Double)
    private fun List<Double>.median():Double {
        val s=sorted()
        return (s[s.size/2]+s[(s.size-1)/2])*.5
    }

    fun detect(luma:IntArray,w:Int,h:Int):Surface {
        require(w > 0 && h > 0 && luma.size == w*h)
        val all=Patch(0,0,w,h)
        if(w<48 || h<48) return Surface(w,h,0.0,0.0,all,emptyList(),0)
        val xs=IntArray(w*h)
        val ys=IntArray(w*h)
        val xCounts=IntArray(w)
        val yCounts=IntArray(h)
        var used=0
        for (y in 1 until h-1) for(x in 1 until w-1) {
            val p=y*w+x
            val v=luma[p]
            if(v>137 && min(luma[p-w],luma[p+w])+52<v) {
                xs[used]=x
                ys[used++]=y
                xCounts[x]++
                yCounts[y]++
            }
        }
        fun edge(hist:IntArray,first:Boolean):Int {
            var n=0
            val order=if(first) hist.indices else hist.lastIndex downTo 0
            for(i in order) {
                n+=hist[i]
                if(n>used/160) return i
            }
            return if(first) 0 else hist.size
        }
        val pad=max(5,w/18)
        val bounds=Patch(max(0,edge(xCounts,true)-pad),max(0,edge(yCounts,true)-pad),
            min(w,edge(xCounts,false)+pad),min(h,edge(yCounts,false)+pad))
            .takeIf{used>120 && it.right-it.left>w/4 && it.bottom-it.top>h/4} ?: all
        val glare=lights(luma,w,h,bounds)
        fun flat()=Surface(w,h,0.0,0.0,bounds,glare,0)
        if(used<120 || used>w*h/4) return flat()
        val bands=ArrayList<Band>(6)
        val hist=IntArray(h+w+4)
        val scores=LongArray(77)
        var a=0
        var b=0
        for(i in 0..5) {
            while(a<used && ys[a]*7<i*h) a++
            while(b<used && ys[b]*7<(i+2)*h) b++
            if(b-a<max(70,w/3)) continue
            val step=max(1,(b-a)/2800)
            var sum=0L
            for(j in a until b) sum+=ys[j]
            for(k in -38..38) {
                hist.fill(0)
                for(j in a until b step step) {
                    val bin=ys[j]+(k*(w-2*xs[j])+100*w+100)/200
                    hist[bin]++
                }
                var score=0L
                for(j in 1 until hist.size) {
                    score+=hist[j].toLong()*(10*hist[j]+9*hist[j-1])
                }
                scores[k+38]=score
            }
            val winner=scores.indices.maxByOrNull{scores[it]} ?: continue
            if(scores[winner]<scores.sortedArray()[38]*1.17 || winner==0 || winner==76) continue
            bands.add(Band(sum.toDouble()/(b-a)-h/2.0,(winner-38)*.01))
        }
        if(bands.size<2) return flat()
        val differences=mutableListOf<Double>()
        for((i,first) in bands.withIndex()) for(j in i+1 until bands.size) {
            val last=bands[j]
            if(last.y-first.y>h*.20) differences.add((last.tilt-first.tilt)/(last.y-first.y))
        }
        val trend=if(differences.size>=3) (differences.median()*w).coerceIn(-.33,.33) else 0.0
        val slope=bands.map{it.tilt-it.y*trend/w}.median()
        val consistent=bands.count{abs(it.tilt-slope-it.y*trend/w)<.04}
        if(consistent<max(2,(bands.size*2+2)/3)||abs(slope)>.36) return flat()
        return Surface(w,h,slope,trend,bounds,glare,consistent)
    }

    // Local saturation matters even when other, unobstructed cards are readable.
    // Evaluate connected patches, not sparse white strokes on a dark background.
    private fun lights(luma:IntArray,w:Int,h:Int,display:Patch):List<Patch> {
        val tile=max(5,min(w,h)/25)
        val cols=w/tile
        val rows=h/tile
        val bright=BooleanArray(cols*rows)
        for(y in 0 until rows) for(x in 0 until cols) {
            val left=x*tile
            val top=y*tile
            if(left+tile/2 !in display.left..display.right || top+tile/2 !in display.top..display.bottom) continue
            var lit=0
            for(v in top until top+tile) for(u in left until left+tile)
                if(luma[v*w+u]>=227) lit++
            bright[y*cols+x]=lit*100>=tile*tile*65
        }
        val patches=mutableListOf<Patch>()
        val queue=IntArray(bright.size)
        for(start in bright.indices) {
            if(!bright[start]) continue
            var end=0
            var pos=0
            fun offer(index:Int) {
                if(index in bright.indices && bright[index]) {
                    bright[index]=false
                    queue[end++]=index
                }
            }
            offer(start)
            var x0=cols;var x1=0;var y0=rows;var y1=0
            while(pos<end) {
                val k=queue[pos++]
                val x=k%cols
                val y=k/cols
                x0=min(x0,x); x1=max(x1,x); y0=min(y0,y); y1=max(y1,y)
                if(x>0) offer(k-1)
                if(x+1<cols) offer(k+1)
                offer(k-cols);offer(k+cols)
            }
            if(end>=2 && (x1-x0+1)<cols*.85) {
                patches.add(Patch(max(0,(x0-1)*tile),max(0,(y0-1)*tile),
                    min(w,(x1+2)*tile),min(h,(y1+2)*tile)))
            }
        }
        return patches.sortedByDescending{(it.right-it.left)*(it.bottom-it.top)}.take(3)
    }
}
