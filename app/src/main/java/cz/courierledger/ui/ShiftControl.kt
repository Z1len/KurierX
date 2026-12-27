package cz.courierledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.RouteMoneyInput
import cz.courierledger.domain.Money
import cz.courierledger.trips.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter

private val stageFormat = DateTimeFormatter.ofPattern("HH:mm")
private fun moment(time: Long?): String = time?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(stageFormat) }.orEmpty()
private fun durationMs(ms: Long?): String {
    val n = ms?.takeIf { it >= 0L }?.div(60_000) ?: return "—"
    return if (n < 60) "$n мин" else "${n/60} ч ${n%60} мин"
}
private val marks = listOf("Во фронте", "Упала рампа", "Выезд", "Возврат")

@Composable
internal fun ShiftModeSettings() {
    val context = LocalContext.current
    val clock = remember { ShiftClock(context) }
    val version by timingRevision(context).collectAsState()
    val simple = remember(version) { clock.nextSimple }
    val autoNext = remember(version) { clock.autoNext }
    Column(Modifier.fillMaxWidth().padding(vertical=10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Стиль учёта", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!simple, { clock.nextSimple = false }, { Text("Полный") })
            FilterChip(simple, { clock.nextSimple = true }, { Text("Упрощённый") })
        }
        Text(if (simple) "Со следующей смены достаточно один раз считать историю за день." else
            "Со следующей смены доступны очередь, рампа, выезд и возврат. История сохраняется.",
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Следующий клиент по GPS", Modifier.weight(1f))
            Switch(autoNext, { clock.autoNext = it })
        }
        Text("В полном режиме, если включена проверка возврата. Меняется только карточка клиента.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ShiftControl(repo: CourierRepository, state: MainUiState, input: TripInput,
                          activeTrip: TripDraft?, onOpenScanner: () -> Unit, onStart: () -> Unit,
                          onLongQueue: (Long, Long) -> Unit) {
    val context = LocalContext.current
    val clock = remember { ShiftClock(context) }
    val version by timingRevision(context).collectAsState()
    val shift = state.activeShift
    val simple = remember(shift?.id, version) { if (shift == null) clock.nextSimple else clock.simple(shift.id) }
    if (shift == null) {
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(54.dp)) {
            Text(if (simple) "Начать упрощённую смену" else "Встать во фронту")
        }
        return
    }
    val routes = state.activeRoutes.filter { it.shiftId == shift.id && it.confirmed }.sortedBy { it.id }
    if (simple && activeTrip == null) {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Упрощённая смена", style = MaterialTheme.typography.titleLarge)
                if (routes.isEmpty()) {
                    Text("В конце дня пролистай Historie zakázek. Очередь и рампа не нужны.")
                    Button(onClick=onOpenScanner, modifier=Modifier.fillMaxWidth()) {
                        Text(if (input.rows.isEmpty()) "Считать историю за день" else "Проверить заказы · ${input.rows.size}")
                    }
                } else {
                    Text("История подтверждена. Исправить заказ можно в закрытой трассе.")
                }
            }
        }
        return
    }
    val live = remember(version,activeTrip?.token,shift.id) { clock.live(shift.id,activeTrip) }
    val last = routes.lastOrNull()
    val previous = remember(version,last?.id) { last?.let { clock.read(shift.id,it.id) } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(shift.id,version) { while(true) { now=System.currentTimeMillis();delay(15_000) } }
    var edit by remember(shift.id, activeTrip?.token,last?.id) { mutableStateOf(false) }
    var editLast by remember(shift.id, last?.id) { mutableStateOf(false) }
    val since = live.arrival ?: live.start ?: live.ramp ?: live.queue ?: previous?.arrival
    val title = when {
        live.arrival != null -> "Мимо фронты"
        activeTrip != null -> "Вне склада"
        live.ramp != null -> "Погрузка"
        live.queue != null -> "В очереди"
        previous?.arrival != null -> "Мимо фронты"
        else -> "Смена открыта"
    }
    fun arrived() {
        activeTrip?.let {
            clock.arrive(it)
            ArrivalState(context.applicationContext, it.token).dismiss()
            WarehouseService.stop(context)
        }
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(if (since == null) title else "$title с ${moment(since)}", style = MaterialTheme.typography.titleLarge)
            if (since != null) Text(durationMs((now-since).coerceAtLeast(0)),color=MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold)
            if (activeTrip != null) {
                if (live.arrival == null) {
                    Button(onClick={ arrived() }, modifier=Modifier.fillMaxWidth()) { Text("Я уже на складе") }
                    OutlinedButton(onClick={ arrived();input.history=true;onOpenScanner() },modifier=Modifier.fillMaxWidth()) { Text("Сверить сейчас") }
                } else {
                    Text("Возврат отмечен. Можно сверить историю позже.")
                    Button(onClick={ input.history=true;onOpenScanner() },modifier=Modifier.fillMaxWidth()){Text("Сверить и закрыть трассу")}
                }
            } else if (live.ramp != null) {
                Button(onClick=onOpenScanner,modifier=Modifier.fillMaxWidth()) { Text(if(input.hasPlan) "К списку заказов" else "Сканировать заказы") }
            } else if (live.queue != null) {
                Button(onClick={ clock.ramp(shift.id,System.currentTimeMillis())?.let{onLongQueue(shift.id,it)} },
                    modifier=Modifier.fillMaxWidth()) { Text("Упала рампа") }
            } else {
                if (last!=null && shift.plannedRings>0 && routes.sumOf { EarningsCalculator.rings(it.routeType) } >= shift.plannedRings) {
                    ExtraRun(repo, last.warehouse, shift.date, now, version)
                }
                Button(onClick={clock.queue(shift.id,System.currentTimeMillis())},modifier=Modifier.fillMaxWidth()) { Text("Встать во фронту") }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(onClick={edit=true}) { Text("Исправить время") }
                if(last!=null) TextButton(onClick={editLast=true}) { Text("Прошлая трасса") }
            }
        }
    }
    if(edit) EditStage(live,shift,previous?.arrival ?: shift.startedAt,null,if(activeTrip==null) 2 else 4,
        lockStart = activeTrip != null,onDismiss={edit=false}) { value ->
        clock.save(shift.id,null,value,activeTrip)
        if(value.arrival!=null) arrived()
        edit=false
    }
    if(editLast && last!=null) EditRouteStage(clock,shift,routes,routes.lastIndex,live.queue){ editLast=false }
}

@Composable
internal fun ShiftBreakdown(repo: CourierRepository, shift: ShiftEntity) {
    val context = LocalContext.current
    val rows by repo.dao.observeRoutesForShift(shift.id).collectAsState(initial=emptyList())
    val clock = remember { ShiftClock(context) }
    val version by timingRevision(context).collectAsState()
    if (clock.simple(shift.id) || rows.isEmpty()) return
    val all = remember(rows,version){rows.map { r-> clock.read(shift.id,r.id).let {it.copy(start=it.start ?: r.startedAt)} }}
    var edit by remember(rows) { mutableStateOf<Int?>(null) }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("Этапы смены",style=MaterialTheme.typography.titleLarge)
            all.forEachIndexed{i,t->
                TextButton(onClick={edit=i}){Text("Трасса №${i+1} · исправить отметки")}
                Text(t.values.mapIndexed { n, v-> marks[n]+"  "+moment(v).ifBlank{"—"} }.joinToString("   ·   "))
                val end=if(i==all.lastIndex) shift.endedAt ?: clock.live(shift.id).queue else all[i+1].queue
                Text("Очередь ${durationMs(t.waiting)} · Погрузка ${durationMs(t.loading)}\nВне склада ${durationMs(t.outside)} · Мимо фронты ${durationMs(t.between(end))}",
                    style=MaterialTheme.typography.bodySmall)
            }
        }
    }
    edit?.let { i -> EditRouteStage(clock,shift,rows,i,clock.live(shift.id).queue){edit=null} }
}

@Composable
private fun EditRouteStage(clock: ShiftClock,shift: ShiftEntity,rows: List<RouteEntity>,i: Int,next: Long?,dismiss: () -> Unit){
    val r=rows[i]
    val value=clock.read(shift.id,r.id).let { it.copy(start=it.start ?: r.startedAt) }
    val before=rows.getOrNull(i-1)?.let{clock.read(shift.id,it.id).arrival ?: it.finishedAt} ?: shift.startedAt
    val after=rows.getOrNull(i+1)?.let { clock.read(shift.id,it.id).queue ?: it.startedAt } ?: next
    EditStage(value, shift, before,listOfNotNull(after,r.finishedAt,shift.endedAt).minOrNull(),4,false,dismiss) {
        clock.save(shift.id,r.id,it)
        dismiss()
    }
}

@Composable
private fun EditStage(value: Stamps, shift: ShiftEntity, minimum: Long?, maximum: Long?, fields: Int,
                      lockStart: Boolean, onDismiss: () -> Unit, onSave: (Stamps) -> Unit){
    var entered by remember(value) { mutableStateOf(value.values.map(::moment)) }
    var error by remember { mutableStateOf(false) }
    fun parse() : Stamps? {
        val date=LocalDate.parse(shift.date)
        val zone=ZoneId.systemDefault()
        val end=maximum ?: System.currentTimeMillis()
        val times=mutableListOf<Long?>()
        entered.forEachIndexed { i,s ->
            if(s==moment(value.values[i])) times.add(value.values[i])
            else if (s.isBlank()) times.add(null)
            else {
                val t=runCatching{ LocalTime.parse(s.trim()) }.getOrNull() ?: return null
                val at=date.atTime(t).atZone(zone)
                val lower=times.filterNotNull().lastOrNull() ?: minimum
                val raw=at.toInstant().toEpochMilli()
                val adapted=if(lower != null && raw<lower && end>=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                    at.plusDays(1).toInstant().toEpochMilli() else raw
                times.add(adapted)
            }
        }
        return Stamps(times[0],times[1],times[2],times[3]).takeIf {
            it.valid(minimum,end) && (fields==4 || it.ramp==null || it.queue!=null)
        }
    }
    AlertDialog(onDismissRequest=onDismiss,title={Text("Время этапов")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Формат ЧЧ:ММ. Неизвестную отметку оставь пустой.")
            entered.take(fields).forEachIndexed{i,s->
                OutlinedTextField(s,{ text -> entered=entered.toMutableList().apply{set(i,text.take(5))};error=false },
                    enabled=!lockStart || i!=2,label={Text(marks[i])},singleLine=true)
            }
            if(error) Text("Проверь время и порядок отметок в пределах смены.",color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={TextButton(onClick={val result=parse(); if(result==null) error=true else onSave(result)}){Text("Сохранить")}},
        dismissButton={TextButton(onClick=onDismiss){Text("Назад")}})
}

@Composable
private fun ExtraRun(repo: CourierRepository, warehouse: Warehouse, date: String, now: Long, revision: Long) {
    val context=LocalContext.current
    var type by remember(warehouse){mutableStateOf(RouteType.OT)}
    var result by remember(type, warehouse, date){mutableStateOf<String?>(null)}
    LaunchedEffect(type,warehouse,date,now/3_600_000L,revision){
        val chosen=type
        result=withContext(Dispatchers.IO){
            val local=Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
            val rates=repo.dao.rateFor(date)
            val samples=repo.dao.reportRoutes().mapNotNull{ row ->
                val r=row.route
                val uid=r.accountUid?.takeIf{ it.isNotBlank() } ?: return@mapNotNull null
                if(!r.confirmed || r.warehouse!=warehouse || r.routeType!=chosen || row.factual<=0) return@mapNotNull null
                val t=ShiftClock(context).read(r.shiftId,r.id)
                val q=t.queue ?: return@mapNotNull null
                val end=t.arrival ?: return@mapNotNull null
                val day=Instant.ofEpochMilli(q).atZone(local.zone)
                if(!t.valid(null,now) || t.waiting==null || end<=q || now-q !in 1..90L*86_400_000 ||
                    day.dayOfWeek!=local.dayOfWeek || kotlin.math.abs(day.hour*60+day.minute-local.hour*60-local.minute)>60) return@mapNotNull null
                val money=EarningsCalculator.route(RouteMoneyInput(LocalDate.parse(date),chosen,row.factual,0,
                    rates?.mondayThursdayHellers ?: 5000L,rates?.fridaySundayHellers ?: 8000L)).gross.hellers
                RunSample(uid,row.factual.toLong(),money,row.tips,t.waiting ?: 0L,end-q)
            }
            if(!enoughRuns(samples)) "Мало данных. Нужно 20 похожих выездов от 5 курьеров за 90 дней."
            else {
                fun span(f:(RunSample)->Long, format:(Long)->String):String{
                    val xs=samples.map(f).sorted()
                    return format(xs[xs.lastIndex/4])+" – "+format(xs[3*xs.lastIndex/4])
                }
                val kc:(Long)->String={Money(it).czkText()}
                "По ${samples.size} похожим выездам · ${span({it.orders},{it.toString()})} заказов\nОплата ${span({it.base},kc)} · чаевые ${span({it.tips},kc)}\n"+
                    "Очередь ${span({it.wait},::durationMs)} · возврат ${span({it.duration},{moment(now+it)})}\n"+
                    "С учётом ожидания ${span({(it.base+it.tips)*3_600_000L/it.duration},kc)} в час"
            }
        }
    }
    Text("Ещё одна трасса?",fontWeight=FontWeight.Bold)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        listOf(RouteType.OT,RouteType.REGION).forEach{kind-> FilterChip(type==kind,{type=kind},{ Text(if(kind==RouteType.OT)"OT" else "Region") }) }
    }
    Text(result ?: "Сопоставляем похожие выезды…",style=MaterialTheme.typography.bodyMedium)
}
internal data class RunSample(val owner:String,val orders:Long,val base:Long,val tips:Long,val wait:Long,val duration:Long)
internal fun enoughRuns(samples:List<RunSample>) = samples.size>=20 && samples.map{it.owner}.distinct().size>=5
