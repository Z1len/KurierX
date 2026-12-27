package cz.courierledger.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.addresses.*
import cz.courierledger.domain.Money
import cz.courierledger.fuel.Geo
import cz.courierledger.fuel.Warehouses
import cz.courierledger.maps.*
import cz.courierledger.settings.AppSettings
import cz.courierledger.settings.MapProvider
import cz.courierledger.trips.RouteCheck
import cz.courierledger.trips.Stop
import cz.courierledger.trips.bagLabel
import cz.courierledger.trips.bagTotal
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val accent = Color(0xffff682f)
private val fine = Color(0xff54e4b6)
private val hot = Color(0xffff747e)
private val blue = Color(0xff92c6ff)
private val muted = Color(0xffa6afbe)
private val panelColor = Color(0xff191c22)
private val lineColor = Color(0xff2e333c)
private val edge = RoundedCornerShape(16.dp)

private enum class Panel { OVERVIEW, STOPS, CARD }

@Composable
private fun Header(title:String, back:()->Unit, action:ImageVector, what:String, click:()->Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        IconButton(onClick=back,modifier=Modifier.size(40.dp)) { Icon(Icons.Rounded.ArrowBack,"Назад") }
        Text(title,Modifier.weight(1f),fontSize=21.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
        IconButton(onClick=click,modifier=Modifier.background(panelColor,CircleShape).border(1.dp,lineColor,CircleShape).size(40.dp)) {
            Icon(action,what,Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Badge(label:String,color:Color) {
    Text(label,Modifier.background(color.copy(.11f),RoundedCornerShape(8.dp)).padding(horizontal=9.dp,vertical=5.dp),
        fontWeight=FontWeight.Bold,color=color,fontSize=12.sp,lineHeight=16.sp)
}

@Composable
private fun Action(label:String, symbol:ImageVector, modifier:Modifier, main:Boolean=false, enabled:Boolean=true, click:()->Unit) {
    Button(onClick=click,enabled=enabled,shape=edge,modifier=modifier.heightIn(min=54.dp),
        contentPadding=PaddingValues(horizontal=8.dp,vertical=10.dp),
        colors=ButtonDefaults.buttonColors(containerColor=if(main) accent else Color(0xff23272f),
            contentColor=if(main) Color(0xff100c09) else Color.White)) {
        Icon(symbol,null,Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label,fontWeight=FontWeight.Bold,fontSize=15.sp,lineHeight=18.sp)
    }
}

@Composable
private fun Metrics(vararg values:Pair<String,String>) {
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        values.forEachIndexed { i,(value,title) ->
            if(i>0) VerticalDivider(Modifier.height(36.dp),color=lineColor)
            Column(Modifier.weight(1f).padding(start=if(i==0) 4.dp else 14.dp)) {
                Text(value,fontWeight=FontWeight.Bold,fontSize=21.sp,maxLines=if ('?' in value) 2 else 1,overflow=TextOverflow.Ellipsis)
                Text(title,color=muted,fontSize=12.sp)
            }
        }
    }
}

@Composable
private fun Link(symbol:ImageVector, title:String, right:String, color:Color, click:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=click).heightIn(min=53.dp).padding(horizontal=13.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Icon(symbol,null,Modifier.size(20.dp),color)
        Text(title,Modifier.weight(1f),fontSize=14.sp,lineHeight=17.sp,fontWeight=FontWeight.SemiBold)
        if (right.isNotEmpty()) Text(right,fontWeight=FontWeight.Bold,color=color,fontSize=13.sp)
        Icon(Icons.Rounded.ChevronRight,null,Modifier.size(16.dp),muted)
    }
}

// A tip from the pre-departure list is a preview, never confirmed income.
// Keep zero visible. A missing reading is a different state.
internal fun orderFacts(bags:Int, floor:String, tip:Long?, suggested:Long?, cancelled:Boolean=false,
                        reviewing:Boolean=false, camera:Boolean=false) = buildAnnotatedString {
    val pending = Color(0xFFFFBE68)
    withStyle(SpanStyle(color=if(bags<0) pending else Color.White, fontWeight=FontWeight.SemiBold)) {
        append("${bagLabel(bags)} пак.")
    }
    val level = if (camera && floor.length>7) floor.take(6)+"…" else floor
    append("  ·  этаж ${level.ifBlank { "—" }}  ·  ")
    val color = when {
        cancelled -> hot
        tip != null -> fine
        suggested != null || reviewing -> pending
        else -> muted
    }
    withStyle(SpanStyle(color=color, fontWeight=FontWeight.SemiBold)) {
        append(when {
            cancelled -> "Отмена"
            tip != null -> "Чаевые ✓ ${Money(tip).czkText()}"
            suggested != null -> if(camera) "Чаевые ≈ ${Money(suggested).czkText()}"
                else "Чаевые ${Money(suggested).czkText()} до сверки"
            reviewing -> "Сверить чаевые"
            else -> "Чаевые ?"
        })
    }
}

@Composable
internal fun OrderSummary(stop:Stop, modifier:Modifier=Modifier, large:Boolean=false,
                          reviewing:Boolean=false, onAddName:(()->Unit)?=null) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),
            verticalAlignment=Alignment.CenterVertically) {
            if(stop.fullName.isBlank() && onAddName!=null) {
                Row(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .clickable(onClick=onAddName).heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Add,null,Modifier.size(18.dp),accent)
                    Text("Добавить имя",fontWeight=FontWeight.Bold,color=accent,fontSize=14.sp,lineHeight=17.sp)
                }
            } else Text(stop.fullName.ifBlank { "Имя не считано" },Modifier.weight(1f),
                fontWeight=FontWeight.Bold,fontSize=if(large) 20.sp else 16.sp,
                lineHeight=if(large) 24.sp else 20.sp,color=if(stop.fullName.isBlank()) muted else Color.White)
            if(stop.window.isNotBlank()) Text(stop.window,fontSize=11.sp,fontWeight=FontWeight.Medium,
                color=muted,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=112.dp))
        }
        Text(orderFacts(stop.bags,stop.floor,stop.tip,stop.suggestedTip,stop.cancelled,reviewing),
            fontSize=if(large) 14.sp else 13.sp,lineHeight=18.sp,color=muted)
        Text(stop.address,fontSize=if(large) 17.sp else 14.sp,lineHeight=if(large) 22.sp else 18.sp,
            fontWeight=FontWeight.Medium,color=Color(0xFFD4DCE7))
    }
}

@Composable
private fun StopLine(index:Int,stop:Stop,hint:RouteHint,repeat:Boolean,current:Boolean,
                     onAddName:(()->Unit)?,click:()->Unit) {
    val warning = hint.difficult
    val tint = when { warning -> hot; current -> accent; hint.tags.isNotEmpty() -> fine; else -> muted }
    Row(Modifier.fillMaxWidth().clip(edge).background(if(warning) Color(0xff2d191e) else Color.Transparent)
        .then(if(warning) Modifier.border(1.dp,Color(0xff683038),edge) else Modifier)
        .clickable(onClick=click).padding(horizontal=7.dp,vertical=10.dp),horizontalArrangement=Arrangement.spacedBy(11.dp)) {
        Badge((index+1).toString().padStart(2,'0'),tint)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            OrderSummary(stop,onAddName=onAddName)
            Text(hint.tags.sortedByDescending { it.caution }.joinToString("  ·  "){it.label}.ifBlank {
                if(hint.loading) "Ищем адрес…" else "Нет отметок" },fontSize=12.sp,lineHeight=17.sp,
                fontWeight=FontWeight.SemiBold,color=if(warning) hot else if(hint.tags.isNotEmpty()) fine else muted)
            if(hint.note.isNotBlank()) Text(hint.note,color=muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(repeat) Text("↗  Один адрес · отдельный заказ",color=blue,fontSize=12.sp)
            if(hint.pins.isNotEmpty()) Text("📍 Точек · ${hint.pins.size}",fontSize=12.sp,color=blue)
        }
    }
}

@Composable
private fun pinNavigation(): (Geo)->Unit {
    val context = LocalContext.current
    val provider = remember { AppSettings(context).mapProvider }
    return { point ->
        val lat = point.lat
        val lon = point.lon
        val link = when(provider) {
            MapProvider.GOOGLE_MAPS -> "https://www.google.com/maps/dir/?api=1&destination=$lat,$lon"
            MapProvider.WAZE -> "https://waze.com/ul?ll=$lat,$lon&navigate=yes"
            MapProvider.MAPY_CZ -> "https://mapy.com/fnc/v1/showmap?center=$lon,$lat&zoom=18&marker=true"
        }
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(link))) }
            .onFailure { Toast.makeText(context,"Навигатор недоступен",Toast.LENGTH_SHORT).show() }
    }
}

private fun RouteHint.destination() = pins.firstOrNull { it.kind==PinKind.ENTRANCE }?.point ?: point ?: pins.firstOrNull()?.point

@Composable
internal fun AddressPinMap(address:String,hint:RouteHint,modifier:Modifier) {
    val context = LocalContext.current
    var full by remember(address) { mutableStateOf(false) }
    var editor by remember(address) { mutableStateOf<Pair<Geo,AddressPin?>?>(null) }
    val go = pinNavigation()
    val entrance = hint.pins.firstOrNull { it.kind==PinKind.ENTRANCE }?.point ?: hint.point
    val nearest = entrance?.let { end -> hint.pins.filter { it.kind==PinKind.PARKING }.minByOrNull { it.point.meters(end) } }
    val pins = hint.pins
    val dots = pins.map { pin ->
        if(pin.kind==PinKind.ENTRANCE) MapDot(pin.point," Вход",DotType.ENTRANCE)
        else MapDot(pin.point,"",DotType.PARKING)
    } + listOfNotNull(hint.point?.let { MapDot(it,"Дом") })
    val path = if(nearest!=null && entrance!=null) listOf(nearest.point,entrance) else emptyList()
    val caption = when {
        !hint.mapsAllowed -> "Карта выключена в «Ещё → Метки адресов»"
        hint.loading && dots.isEmpty() -> "Ищем адрес…"
        dots.isEmpty() -> "Не найден дом. Проверь номер и город."
        nearest!=null && entrance!=null -> "${nearest.point.meters(entrance).roundToInt()} м по прямой"
        else -> "Зажми точку на карте"
    }
    StreetMap(dots,path,modifier,hint.mapsAllowed,true,caption,true,full,{full=it},
        onDot={ idx -> pins.getOrNull(idx)?.let { full=false;editor=it.point to it } ?: run { full=true } },
        onPlace=if(!hint.mapsAllowed) null else { where ->
            if((hint.point ?: entrance)?.meters(where)?.let { it > 800.0 } == true) {
                Toast.makeText(context,"Выбери точку не дальше 800 м от дома",Toast.LENGTH_SHORT).show()
            } else { full=false; editor=where to null }
        })
    if(hint.mapsAllowed && dots.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().clickable { full=true }.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.AddLocationAlt,null,tint=accent,modifier=Modifier.size(24.dp))
            Text("  Добавить вход или парковку",fontWeight=FontWeight.Bold,color=accent,fontSize=14.sp)
        }
    }
    pins.forEachIndexed { i,pin ->
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(pin.kind.label + " · ${i+1}" + (if(pin.shared) "  ·  Общая" else "  ·  Моя"),
                Modifier.weight(1f).clickable {editor=pin.point to pin}.padding(vertical=10.dp),fontSize=13.sp)
            IconButton(onClick={editor=pin.point to pin}) { Icon(if(pin.mine) Icons.Rounded.Edit else Icons.Rounded.Info,"О точке") }
            IconButton(onClick={go(pin.point)}) { Icon(Icons.Rounded.NearMe,"К точке",tint=accent) }
        }
    }
    editor?.let { (point,previous) -> AddressPinEditor(address,point,previous) {editor=null} }
}

internal class RouteScroll(
    val overview: ScrollState,
    val all: LazyListState,
    val warnings: LazyListState,
    val repeated: LazyListState
)

@Composable
internal fun rememberRouteScroll(): RouteScroll {
    val overview = rememberScrollState()
    val all = rememberLazyListState()
    val warnings = rememberLazyListState()
    val repeated = rememberLazyListState()
    return remember(overview, all, warnings, repeated) { RouteScroll(overview, all, warnings, repeated) }
}

@Composable
internal fun RouteBoard(input:TripInput, active:Boolean, routeNo:Int, error:String?, saving:Boolean,
                        onFuel:(String)->Unit,onHome:()->Unit,onEdit:(Int)->Unit,onPlan:()->Unit,
                        onStart:()->Unit,onDiscard:()->Unit, hints:Map<String,RouteHint>,
                        scroll: RouteScroll = rememberRouteScroll()) {
    val rows = input.rows
    val context = LocalContext.current
    val settings = remember { AppSettings(context) }
    val depot = Warehouses.addresses.getValue(input.warehouse)
    val online = hints.values.any { it.mapsAllowed }
    val repeats = remember(rows) { RouteCheck.repeats(rows) }
    val problems = rows.indices.filter { hints[rows[it].address]?.difficult==true }
    val same = rows.indices.filter { rows[it].key in repeats }
    var directEdit by remember(input) { mutableStateOf(input.editClients) }
    var panel by remember(input) { mutableStateOf(if (directEdit) Panel.STOPS else Panel.OVERVIEW) }
    LaunchedEffect(panel) { if (panel == Panel.OVERVIEW) directEdit = false }
    LaunchedEffect(input) { input.editClients = false }
    var previous by remember(input) { mutableStateOf(Panel.OVERVIEW) }
    var filter by remember(input) { mutableIntStateOf(0) }
    var detail by remember(input) { mutableIntStateOf(0) }
    var full by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf(false) }
    val listState = when (filter) { 1 -> scroll.warnings; 2 -> scroll.repeated; else -> scroll.all }
    fun selectStop(pos: Int) {
        input.token?.let { token ->
            val state = ArrivalState(context.applicationContext, token)
            state.prefs.edit().putString("manual_stop_token", token).apply()
        }
        input.selected=pos
    }
    val current = input.selected.coerceIn(rows.indices)
    val pos = if(panel==Panel.CARD) detail.coerceIn(rows.indices) else current
    val stop = rows[pos]
    val hint = hints[stop.address] ?: RouteHint()
    val parking = hint.pins.filter { it.kind==PinKind.PARKING }.minByOrNull { pin ->
        hint.destination()?.let { pin.point.meters(it) } ?: 0.0 }
    val go = pinNavigation()
    fun navigate(address:String) {
        MapLauncher.openAddress(context,address,settings.mapProvider).onFailure {
            Toast.makeText(context,"Не удалось открыть навигатор",Toast.LENGTH_SHORT).show()
        }
    }
    fun open(index:Int) { full=false;previous=panel;detail=index;panel=Panel.CARD }
    fun list(which:Int) { filter=which;panel=Panel.STOPS }
    fun back() {
        when(panel) {
            Panel.CARD -> panel=previous
            Panel.STOPS -> panel=Panel.OVERVIEW
            Panel.OVERVIEW -> onHome()
        }
    }
    BackHandler(enabled=!full) { back() }
    val known = rows.indices.mapNotNull { i -> hints[rows[i].address]?.destination()?.let { i to it } }
    val start = hints[depot]?.point
    val lastFix by WarehouseService.position.collectAsState()
    val shownFix by produceState<Geo?>(null,lastFix,active,online) {
        value = null
        val live = lastFix?.takeIf { active && online && it.first == input.token } ?: return@produceState
        val state = ArrivalState(context,live.first)
        val ttl = 60_000L - (System.currentTimeMillis() - live.second.time)
        if (ttl in 1L..60_000L && state.enabled && state.precise && state.approved) {
            value = live.second.point
            delay(ttl)
            value = null
            WarehouseService.position.compareAndSet(live,null)
        }
    }
    val dots = known.map { (idx,point) ->
        MapDot(point,(idx+1).toString(),warning=idx in problems,repeat=idx in same,active=active && idx==current)
    } + listOfNotNull(start?.let {MapDot(it,"",DotType.DEPOT)},shownFix?.let { MapDot(it,"",DotType.START) })
    val points = listOfNotNull(start) + known.map { it.second } + listOfNotNull(start)
    val complete = known.size==rows.size && start!=null
    // Editing several positions must not queue a road request per tap for a hidden map.
    val drawRoad = online && complete && panel == Panel.OVERVIEW
    val road by key(points,drawRoad) {
        val ready = if (drawRoad) RouteRoad.cached(points) else null
        produceState<RoadShape?>(ready) {
            if (drawRoad && ready == null) value = RouteRoad.route(points)
        }
    }
    val label = when {
        !online -> "Включи карту в «Ещё → Метки адресов»"
        !complete && hints.values.any { it.loading } -> "Ищем точки · ${known.size}/${rows.size}"
        !complete -> "Схема · ${known.size}/${rows.size}" + if(start==null) " · Нет склада" else ""
        road==null -> "Схема · по прямой"
        else -> "Маршрут · OSRM"
    }
    val routeTitle = "Трасса " + routeNo.toString().padStart(2,'0')
    val sum = bagTotal(rows)
    val missingBags = rows.indexOfFirst { !it.cancelled && it.bags < 0 }
    Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
        when(panel) {
            Panel.OVERVIEW -> Header(routeTitle,::back,Icons.Rounded.FormatListBulleted,"Адреса трассы"){list(0)}
            Panel.STOPS -> Header("Адреса трассы",::back,Icons.Rounded.Map,"Обзор"){panel=Panel.OVERVIEW}
            Panel.CARD -> Header("Карточка адреса",::back,Icons.Rounded.Edit,"Правка заказа"){onEdit(pos)}
        }
        if(error!=null || input.persistenceError) Text(error ?: "Сохранить изменения не удалось",color=hot)
        if(panel!=Panel.CARD) Row(Modifier.fillMaxWidth().padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("${input.type}   /   ${rows.size} ЗАК.",fontWeight=FontWeight.Bold,color=accent,fontSize=12.sp,letterSpacing=1.sp)
            Spacer(Modifier.weight(1f))
            when {
                panel==Panel.STOPS -> Text("$sum пак.",color=muted,fontSize=14.sp)
                active -> Badge("●   В пути",fine)
                else -> Text(warehouseLabel(input.warehouse),color=muted,fontSize=13.sp)
            }
        }
        when(panel) {
            Panel.STOPS -> {
                Row(Modifier.fillMaxWidth().background(panelColor,edge).border(1.dp,lineColor,edge).padding(4.dp)) {
                    listOf("Все ${rows.size}","Сложные ${problems.size}","Совпадения").forEachIndexed { i,text ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                            .background(if(filter==i) Color(0xff343943) else Color.Transparent)
                            .clickable {filter=i}.heightIn(min=42.dp),contentAlignment=Alignment.Center) {
                            Text(text,color=if(filter==i) Color.White else muted,fontSize=12.sp,fontWeight=FontWeight.Bold)
                        }
                    }
                }
                val indices=when(filter) { 1->problems; 2->same; else->rows.indices.toList() }
                LazyColumn(Modifier.weight(1f),state=listState,contentPadding=PaddingValues(vertical=12.dp)) {
                    if(indices.isEmpty()) item { Text(if(filter==1)"Нет предупреждений по адресам" else "Совпадений нет",
                        color=muted,modifier=Modifier.padding(vertical=20.dp)) }
                    items(indices,key={it}) { i ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                StopLine(i,rows[i],hints[rows[i].address] ?: RouteHint(),i in same,active && current==i,
                                    onAddName=if (saving) null else ({ onEdit(i) })) {
                                    if (directEdit) onEdit(i) else open(i)
                                }
                            }
                            if (!active && !saving && filter == 0 && rows.size > 1) OrderMoves(input, i)
                        }
                        HorizontalDivider(color=lineColor,modifier=Modifier.padding(start=58.dp))
                    }
                }
            }
            Panel.OVERVIEW -> {
                Column(Modifier.weight(1f).verticalScroll(scroll.overview).padding(top=8.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    StreetMap(dots,road?.line ?: points,Modifier.fillMaxWidth().aspectRatio(1.48f),online,road==null,label,
                        expanded=full,onExpanded={full=it},onDot={ i ->
                            when(dots.getOrNull(i)?.type) {
                                DotType.DEPOT -> {full=false;navigate(depot)}
                                DotType.ORDER -> known.getOrNull(i)?.let { open(it.first) }
                                else -> full = !full
                            }
                        })
                    if(active) {
                        Row(Modifier.fillMaxWidth().clickable { open(current) }.padding(vertical=4.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Badge((current+1).toString().padStart(2,'0'),if(hint.difficult) hot else accent)
                            OrderSummary(stop,Modifier.weight(1f),large=true,
                                onAddName=if(saving) null else ({ onEdit(current) }))
                            Icon(Icons.Rounded.ChevronRight,"Карточка")
                        }
                        AddressFlags(stop.address,hint)
                        Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            IconButton(enabled=current>0,onClick={selectStop(current-1)}) {Icon(Icons.Rounded.ArrowBack,"Предыдущая")}
                            Text("Точка ${current+1} из ${rows.size}",color=muted,fontWeight=FontWeight.SemiBold)
                            FilledTonalButton(enabled=current<rows.lastIndex,onClick={selectStop(current+1)}) { Text("Далее  →") }
                        }
                    } else {
                        val distance = input.remainingKm?.let { "${formatRouteKm(it)} км" }
                            ?: road?.let { String.format(Locale("ru"),"%.1f км",it.meters/1000) } ?: "—"
                        val source = when {
                            input.remainingKm == null -> "По дорогам"
                            input.mileageEdited -> "План"
                            else -> "Rohlík"
                        }
                        Metrics(rows.size.toString() to "Заказов",sum to "Пакетов",distance to source)
                    }
                    Column(Modifier.fillMaxWidth().clip(edge).background(panelColor).border(1.dp,lineColor,edge)) {
                        if (missingBags >= 0) {
                            Link(Icons.Rounded.Edit,"Уточнить пакеты","№${missingBags+1}",Color(0xFFFFC060)) {
                                if (!saving) onEdit(missingBags)
                            }
                            HorizontalDivider(color=lineColor,modifier=Modifier.padding(horizontal=14.dp))
                        }
                        Link(Icons.Rounded.WarningAmber,"Сложные адреса",problems.size.toString(),hot) {list(1)}
                        HorizontalDivider(color=lineColor,modifier=Modifier.padding(horizontal=14.dp))
                        Link(Icons.Rounded.ContentCopy,"Одинаковый адрес",same.size.toString(),blue) {list(2)}
                        HorizontalDivider(color=lineColor,modifier=Modifier.padding(horizontal=14.dp))
                        Link(Icons.Rounded.LocalGasStation,"АЗС по пути","FuelFinder",accent){onFuel(stop.address)}
                    }
                    if(active) {
                        val trip = input.activeDraft
                        val stampVersion by cz.courierledger.trips.timingRevision(context).collectAsState()
                        val arrived = remember(trip, stampVersion) { trip?.let { cz.courierledger.trips.ShiftClock(context).live(it.shiftId,it).arrival } }
                        fun markReturn() {
                            if (trip != null) {
                                cz.courierledger.trips.ShiftClock(context).arrive(trip)
                                ArrivalState(context.applicationContext, trip.token).dismiss()
                                WarehouseService.stop(context)
                            }
                        }
                        if (arrived == null) OutlinedButton(onClick = { markReturn() }, modifier = Modifier.fillMaxWidth()) { Text("Я уже на складе") }
                        else Text("Приезд отмечен. Можно сверить позже.", color = muted)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            TextButton(onClick={markReturn();input.history=true}) { Text("Сверить сейчас") }
                            TextButton(onClick=onDiscard) { Text("Отмена трассы",color=muted,fontSize=12.sp) }
                        }
                    } else TextButton(onClick=onPlan,enabled=!saving){Text("Изменить план и склад")}
                }
                Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    if(active) {
                        Action("К складу",Icons.Rounded.Warehouse,Modifier.weight(1f)){navigate(depot)}
                        Action("В навигатор",Icons.Rounded.NearMe,Modifier.weight(1.35f),true){navigate(stop.address)}
                    } else {
                        Action("Адреса",Icons.Rounded.FormatListBulleted,Modifier.weight(1f)){list(0)}
                        Action("Начать трассу",Icons.Rounded.NearMe,Modifier.weight(1.45f),true,!saving,onStart)
                    }
                }
            }
            Panel.CARD -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Badge((pos+1).toString().padStart(2,'0'),if(hint.difficult) hot else accent)
                        OrderSummary(stop,Modifier.weight(1f),large=true,
                            onAddName=if(saving) null else ({ onEdit(pos) }))
                    }
                    AddressPinMap(stop.address,hint,Modifier.fillMaxWidth().aspectRatio(1.75f))
                    if (stop.bags < 0 && !stop.cancelled) {
                        TextButton(onClick = { onEdit(pos) }, enabled = !saving) { Text("Уточнить количество пакетов") }
                    }
                    Text("Метки адреса",fontWeight=FontWeight.Bold,fontSize=19.sp)
                    Surface(shape=edge,color=panelColor,border=BorderStroke(1.dp,lineColor)) {
                        Box(Modifier.padding(12.dp)){ AddressFlags(stop.address,hint) }
                    }
                    if(pos in same) Text("Другой заказ на тот же адрес. Оплата считается отдельно.",color=blue)
                    if(active) TextButton(onClick={selectStop(pos);panel=Panel.OVERVIEW}){Text("Сделать текущей точкой")}
                }
                Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Action("Метка",Icons.Rounded.Add,Modifier.weight(1f)){tags=true}
                    Action(if(parking!=null)"К парковке" else "В навигатор",Icons.Rounded.NearMe,Modifier.weight(1.45f),true){
                        if(active) selectStop(pos)
                        if(parking!=null) go(parking.point) else navigate(stop.address)
                    }
                }
                if(tags) EditAddressFlags(stop.address){tags=false}
            }
        }
    }
}
