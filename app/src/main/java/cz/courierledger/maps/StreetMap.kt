package cz.courierledger.maps

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.courierledger.fuel.Geo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.*

private data class Tile(val z: Int, val x: Int, val y: Int)
private object Streets {
    private val slots = Semaphore(3)
    private var client: OkHttpClient? = null
    @Synchronized private fun client(context: Context) = client ?: OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir,"osm-basemap"),96L * 1024 * 1024))
        .callTimeout(10,TimeUnit.SECONDS).build().also { client = it }
    suspend fun load(context: Context, t: Tile): ImageBitmap? = withContext(Dispatchers.IO) {
        slots.withPermit {
            ensureActive()
            try {
                val req = Request.Builder().url("https://tile.openstreetmap.org/${t.z}/${t.x}/${t.y}.png")
                    .header("User-Agent","KurierX/2.5.1 (cz.courierledger; https://github.com/Z1len/KurierX)").build()
                client(context).newCall(req).execute().use { r ->
                    if (r.isSuccessful) r.body?.byteStream()?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
                    else null
                }
            } catch (_: java.io.IOException) { null }
        }
    }
}

internal enum class DotType { ORDER, DEPOT, ENTRANCE, PARKING, STATION, START }
internal data class MapDot(val point: Geo, val label: String, val type: DotType = DotType.ORDER,
    val warning: Boolean = false, val repeat: Boolean = false, val active: Boolean = false)

private val night = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    -.23f, -.44f, -.09f, 0f, 210f,
    -.28f, -.31f, -.15f, 0f, 213f,
    -.27f, -.48f, .03f, 0f, 216f,
    0f, 0f, 0f, 1f, 0f
)))
private val ink = Color(0xff0b0d11)
private val fire = Color(0xffff6b36)

@Composable
internal fun StreetMap(dots: List<MapDot>, line: List<Geo>, modifier: Modifier,
                       online: Boolean, dashed: Boolean, caption: String = "",
                       detail: Boolean = false, expanded: Boolean, onExpanded: (Boolean) -> Unit,
                       onDot: (Int) -> Unit, onPlace: ((Geo) -> Unit)? = null) {
    if (dots.isEmpty()) {
        Box(modifier.background(Color(0xff191e25), RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Map,null,Modifier.size(34.dp),tint=fire)
                Text(caption.ifBlank { "Нет координат для карты" },fontSize=13.sp,modifier=Modifier.padding(12.dp))
            }
        }
        return
    }
    if (!expanded) {
        MapPanel(dots,line,modifier.clip(RoundedCornerShape(18.dp)).border(1.dp,Color(0xff303640),RoundedCornerShape(18.dp)),
            online,dashed,caption,detail,false,{ onExpanded(true) },onDot,onPlace)
    } else {
        Spacer(modifier)
        Dialog(onDismissRequest={onExpanded(false)},properties=DialogProperties(usePlatformDefaultWidth=false)) {
            MapPanel(dots,line,Modifier.fillMaxSize().systemBarsPadding(),online,dashed,caption,detail,true,
                { onExpanded(false) },onDot,onPlace)
        }
    }
}

@Composable
private fun MapPanel(dots: List<MapDot>, line: List<Geo>, modifier: Modifier, online: Boolean, dashed: Boolean,
                     caption: String, detail: Boolean, full: Boolean, toggle: () -> Unit,
                     onDot: (Int) -> Unit, onPlace: ((Geo) -> Unit)?) {
    val context = LocalContext.current.applicationContext
    val uri = LocalUriHandler.current
    val density = LocalDensity.current.density.toDouble()
    val tile = density * 256.0
    val markers = dots.map { it.point }
    val path = remember(line) { line.map { it.world() } }
    val images = remember { mutableStateMapOf<Tile,ImageBitmap>() }
    val handlePlace by rememberUpdatedState(onPlace)
    val hit by rememberUpdatedState(onDot)
    BoxWithConstraints(modifier.background(Color(0xff181f28))) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val initial = remember(markers,line,w,h) {
            Viewport.fit(markers + line,w-86*density,h-92*density,tile,detail)
        }
        var overrideView by remember { mutableStateOf<Viewport?>(null) }
        val view = overrideView ?: initial
        val currentView by rememberUpdatedState(view)
        val scale = view.scale(tile)
        fun pixel(p: World) = Offset(((p.x-view.center.x)*scale+w/2.0).toFloat(),((p.y-view.center.y)*scale+h/2.0).toFloat())
        val z = view.zoom.roundToInt().coerceIn(3,19)
        val n = 1 shl z
        val tilePx = scale/n
        val tl = view.at(-w/2.0,-h/2.0,tile)
        val br = view.at(w/2.0,h/2.0,tile)
        val visible = buildSet {
            for (x in floor(tl.x*n).toInt().coerceAtLeast(0)..floor(br.x*n).toInt().coerceAtMost(n-1))
                for (y in floor(tl.y*n).toInt().coerceAtLeast(0)..floor(br.y*n).toInt().coerceAtMost(n-1))
                    add(Tile(z,x,y))
        }
        var failed by remember { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        LaunchedEffect(visible,online,retry) {
            failed = false
            if (!online) { images.clear(); return@LaunchedEffect }
            delay(140)
            images.keys.toList().filterNot { it in visible }.forEach { images.remove(it) }
            coroutineScope {
                visible.filterNot { images.containsKey(it) }.forEach { key ->
                    launch {
                        val image = Streets.load(context,key)
                        if (image != null) images[key] = image else failed = true
                    }
                }
            }
        }
        val gestures = if (full) Modifier.pointerInput(w,h) {
            detectTransformGestures { focus,pan,zoom,_ ->
                overrideView = currentView.move(pan.x.toDouble(),pan.y.toDouble(),zoom.toDouble(),
                    focus.x-w/2.0,focus.y-h/2.0,tile)
            }
        } else Modifier
        // Displace coincident numbers without changing the address or the road geometry.
        val anchors = dots.map { pixel(it.point.world()) }
        val centers = remember(anchors,density) {
            val placed = mutableListOf<Offset>()
            for (a in anchors) {
                var c = a
                for (j in 1..16) {
                    if (placed.none { (it-c).getDistance() < 24*density }) break
                    val radius = (if(j<=8) 26 else 49)*density
                    c = a + Offset((cos(j*PI/4)*radius).toFloat(),(sin(j*PI/4)*radius).toFloat())
                }
                placed += c
            }
            placed.toList()
        }
        val latestCenters by rememberUpdatedState(centers)
        Canvas(Modifier.fillMaxSize().then(gestures).pointerInput(w,h,full) {
            detectTapGestures(onLongPress={ p ->
                handlePlace?.invoke(currentView.at(p.x-w/2.0,p.y-h/2.0,tile).geo())
            },onDoubleTap={ p ->
                if (full) overrideView = currentView.move(0.0,0.0,2.0,p.x-w/2.0,p.y-h/2.0,tile)
                else toggle()
            },onTap={ p ->
                val nearest = latestCenters.indices.minByOrNull { (latestCenters[it]-p).getDistance() }
                if (nearest != null && (latestCenters[nearest]-p).getDistance() < 21*density)
                    hit(nearest)
                else if (!full) toggle()
            })
        }) {
            for(t in visible) {
                val img = images[t] ?: continue
                val x = ((t.x-tl.x*n)*tilePx).roundToInt()
                val y = ((t.y-tl.y*n)*tilePx).roundToInt()
                drawImage(img,dstOffset=IntOffset(x,y),dstSize=IntSize(ceil(tilePx).toInt()+1,ceil(tilePx).toInt()+1),colorFilter=night)
            }
            if (path.size > 1) {
                val road = Path()
                path.forEachIndexed { i,p -> val pt=pixel(p); if (i==0) road.moveTo(pt.x,pt.y) else road.lineTo(pt.x,pt.y) }
                val dash = if(dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),5.dp.toPx())) else null
                fun stroke(d:Float) = Stroke(d.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round,pathEffect=dash)
                drawPath(road,ink.copy(.85f),style=stroke(if(dashed)4f else 7f))
                drawPath(road,fire,style=stroke(if(dashed)2f else 4f))
                if(!dashed) drawPath(road,Color(0xffffba85),style=stroke(1f))
            }
            for(i in anchors.indices) if (anchors[i] != centers[i])
                drawLine(Color.White,anchors[i],centers[i],1.dp.toPx())
        }
        dots.forEachIndexed { i,dot ->
            val pos = centers[i]
            if (pos.x in -120f..w+120f && pos.y in -120f..h+120f) {
                val tint = when {
                    dot.type == DotType.PARKING -> Color(0xff8bc4ff)
                    dot.type == DotType.DEPOT || dot.type == DotType.ENTRANCE -> fire
                    dot.type == DotType.START -> Color(0xff458bff)
                    dot.type == DotType.STATION -> if(dot.active) fire else Color(0xff313843)
                    dot.warning -> Color(0xffff6977)
                    dot.repeat -> Color(0xffffbd62)
                    else -> Color(0xfff6f7fa)
                }
                val fg = if (dot.type==DotType.START || dot.type==DotType.STATION && !dot.active) Color.White else ink
                var measured by remember { mutableStateOf(IntSize.Zero) }
                val round = RoundedCornerShape(if(dot.type==DotType.ORDER) 22.dp else 9.dp)
                Row(Modifier.offset { IntOffset(pos.x.roundToInt()-measured.width/2,pos.y.roundToInt()-measured.height/2) }
                    .onSizeChanged { measured=it }.border(if (dot.active) 3.dp else 1.5.dp,
                        if (dot.active && dot.type==DotType.ORDER) Color(0xff448cff) else ink,round)
                    .background(tint,round).defaultMinSize(25.dp,25.dp).padding(horizontal=5.dp,vertical=3.dp),
                    horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                    val icon = when(dot.type) {
                        DotType.DEPOT -> Icons.Rounded.Warehouse
                        DotType.PARKING -> Icons.Rounded.LocalParking
                        DotType.ENTRANCE -> Icons.Rounded.MeetingRoom
                        DotType.STATION -> Icons.Rounded.LocalGasStation
                        DotType.START -> Icons.Rounded.Navigation
                        else -> null
                    }
                    if(icon!=null) Icon(icon,dot.type.name, Modifier.size(16.dp),tint=fg)
                    if(dot.label.isNotEmpty()) Text(dot.label,color=fg,fontWeight=FontWeight.Bold,fontSize=11.sp,lineHeight=14.sp,maxLines=1)
                }
            }
        }
        val plaque = Modifier.background(ink.copy(.9f),RoundedCornerShape(10.dp))
        Column(Modifier.align(Alignment.TopEnd).padding(8.dp).then(plaque)) {
            IconButton(onClick=toggle,modifier=Modifier.size(40.dp)) {
                Icon(if(full) Icons.Rounded.Close else Icons.Rounded.Fullscreen, if(full)"Свернуть" else "Развернуть карту")
            }
            if(full) {
                IconButton(onClick={overrideView=view.move(0.0,0.0,2.0,0.0,0.0,tile)}) { Icon(Icons.Rounded.Add,"Приблизить") }
                IconButton(onClick={overrideView=view.move(0.0,0.0,.5,0.0,0.0,tile)}) { Icon(Icons.Rounded.Remove,"Отдалить") }
                IconButton(onClick={overrideView=null}) { Icon(Icons.Rounded.CenterFocusStrong,"Показать все точки") }
            }
        }
        val status = when {
            failed -> "Карта не загрузилась · Повторить"
            full && onPlace!=null -> "Зажми место входа или парковки"
            else -> caption
        }
        if(status.isNotBlank()) Text(status,modifier=Modifier.padding(start=8.dp,top=8.dp,end=56.dp).then(plaque)
            .clickable(enabled=failed){ retry++ }.padding(horizontal=8.dp,vertical=4.dp),fontSize=11.sp,lineHeight=14.sp)
        if(online) Text("© OpenStreetMap contributors",modifier=Modifier.align(Alignment.BottomEnd).padding(5.dp)
            .then(plaque).clickable { runCatching { uri.openUri("https://www.openstreetmap.org/copyright") } }
            .padding(horizontal=6.dp,vertical=2.dp),color=Color.White,fontSize=10.sp,lineHeight=13.sp)
    }
}
