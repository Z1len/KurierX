package cz.courierledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.Money
import cz.courierledger.domain.RouteMoneyInput
import cz.courierledger.trips.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
internal fun DayReview(repo: CourierRepository,shift: ShiftEntity,input: TripInput,onHome: () -> Unit) {
    val scope=rememberCoroutineScope()
    var scanning by remember(input){mutableStateOf(false)}
    var saving by remember(input){mutableStateOf(false)}
    var error by remember(input){mutableStateOf<String?>(null)}
    var editing by remember(input){mutableStateOf<Int?>(null)}
    var onlyProblems by remember(input){mutableStateOf(false)}
    var confirm by remember(input){mutableStateOf(false)}
    var erase by remember(input){mutableStateOf(false)}
    var existing by remember(shift.id){mutableStateOf<Boolean?>(null)}
    var rate by remember(shift.id){mutableStateOf<RateRuleEntity?>(null)}
    var splits by remember(input){mutableStateOf(listOf<String>())}
    var types by remember(input){mutableStateOf(listOf<RouteType?>(null))}
    LaunchedEffect(shift.id) {
        try {
            rate=repo.dao.rateFor(shift.date)
            existing=repo.dao.dayOrders(shift.date).isNotEmpty()
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){error="Не удалось проверить сохранённые заказы. Открой экран заново."}
    }
    BackHandler { if (!saving) { if(scanning) scanning=false else onHome() } }
    val rows=input.rows
    val delivered=RouteCheck.delivered(rows)
    val tips=delivered.sumOf{it.tip ?: 0L}
    val minutes=delivered.mapNotNull{it.completionMinute()}
    fun hhmm(value:Int?)=value?.let { LocalTime.of(it/60,it%60).format(DateTimeFormatter.ofPattern("HH:mm")) } ?: "—"
    val repeats=RouteCheck.repeats(rows)
    val visible=rows.indices.sortedBy { rows[it].completionMinute() ?: 1440 }
    fun issue(stop: Stop)=!stop.cancelled && (stop.tip==null || stop.bags<0 || stop.key in repeats)
    val problem=rows.count(::issue)
    val counts=splits.map{it.toIntOrNull() ?: 0} + (delivered.size-splits.sumOf{it.toIntOrNull() ?: 0})
    val groups=types.mapIndexedNotNull{index,t-> t?.let{DayRun(it,counts[index])} }
    val ready=delivered.isNotEmpty() && delivered.all{it.tip!=null} &&
        groups.size==types.size && counts.all{it>0}
    val estimate=groups.sumOf { group ->
        EarningsCalculator.route(RouteMoneyInput(LocalDate.parse(shift.date),group.type,
            group.count.coerceAtLeast(0),0L,rate?.mondayThursdayHellers ?: 5000L, rate?.fridaySundayHellers ?: 8000L)).gross.hellers
    }
    if (scanning) {
        DayHistoryScanner(input,shift.date){scanning=false;onlyProblems=input.rows.any(::issue)}
        return
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Text("История за день",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
            Text(shift.date+" · ${delivered.size} зак. · ${bagTotal(delivered)} пак.")
            Text("Доставки ${hhmm(minutes.minOrNull())} – ${hhmm(minutes.maxOrNull())}")
            Text("Чаевые ${Money(tips).czkText()}",color=MaterialTheme.colorScheme.primary)
            if (input.persistenceError) Text("Не удалось сохранить черновик.",color=MaterialTheme.colorScheme.error)
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }
        if(existing!=false) item {
            Text(if(existing==true)"День учтён. Для изменения сумм открой закрытые трассы." else "Проверяем историю…")
            OutlinedButton(onClick=onHome){Text("К смене")}
        } else {
            item {
                Text("Открой Historie zakázek за этот день. Одинаковые карточки при повторном проходе не добавляются.")
                Button(onClick={scanning=true;error=null},enabled=!saving,modifier=Modifier.fillMaxWidth()) {
                    Text(if (rows.isEmpty())"Сканировать историю" else "Продолжить сканирование")
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(onClick={editing=rows.size},enabled=!saving){Text("+ Вручную")}
                    if (rows.isNotEmpty()) TextButton(onClick={erase=true},enabled=!saving){Text("Убрать черновик")}
                }
            }
            if (rows.isNotEmpty()) item {
                Text("Трассы по порядку",fontWeight=FontWeight.Bold)
                Text("Проверь склад и тип каждой трассы. Количество заказов на последней считается по остатку.",
                    style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    Warehouse.entries.forEach{w->
                        FilterChip(input.warehouse==w,{input.warehouse=w},{Text(when(w){
                            Warehouse.LIBOC->"Liboc"
                            Warehouse.CHRASTANY->"Chrášťany"
                            Warehouse.HORNI_POCERNICE->"HP"
                        })},enabled=!saving)
                    }
                }
                types.forEachIndexed { index,t ->
                    Text("Трасса №${index+1} · ${counts[index]} зак.")
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        RouteType.entries.forEach { kind->
                            FilterChip(t==kind,{types=types.toMutableList().apply{set(index,kind)}},
                                { Text(when(kind){RouteType.OT->"OT";RouteType.REGION->"Region";RouteType.EXPRESS->"Express"}) },
                                enabled=!saving)
                        }
                    }
                    if (index<splits.size) OutlinedTextField(splits[index],{ v ->
                        splits=splits.toMutableList().apply { set(index,v.filter(Char::isDigit).take(3)) }
                    },label={Text("Доставок на трассе №${index+1}")},enabled=!saving,singleLine=true,
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    TextButton(onClick={splits=splits+"";types=types+listOf<RouteType?>(null)},
                        enabled=!saving && types.size<delivered.size){Text("+ Трасса")}
                    if(splits.isNotEmpty())TextButton(onClick={splits=splits.dropLast(1);types=types.dropLast(1)},enabled=!saving){Text("Убрать последнюю")}
                }
                Text(if (ready) "Итого с чаевыми · ${Money(estimate+tips).czkText()}" else "Итог предварительный. Проверь чаевые, тип и количество заказов на трассах.")
                Button(onClick={confirm=true},enabled=ready && !saving,modifier=Modifier.fillMaxWidth()){Text("Подтвердить день")}
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(!onlyProblems,{onlyProblems=false},{Text("Все · ${rows.size}")})
                    FilterChip(onlyProblems,{onlyProblems=true},{Text("Проверить · $problem")})
                }
            }
            itemsIndexed(visible.filter{!onlyProblems || issue(rows[it])}){_,idx->
                val stop=rows[idx]
                ElevatedCard(Modifier.fillMaxWidth().clickable(enabled=!saving){editing=idx}) {
                    Column(Modifier.padding(12.dp)){
                        Text("${hhmm(stop.completionMinute())} · ${stop.fullName.ifBlank { stop.address }}")
                        if(stop.fullName.isNotBlank()) Text(stop.address)
                        Text(if(stop.cancelled) "Отмена" else "${bagLabel(stop.bags)} пак. · ${stop.tip?.let{Money(it).czkText()} ?: "проверь чаевые"}")
                        if(stop.key in repeats) Text("Повтор адреса. Проверь карго.",color=MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        }
    }
    editing?.let { idx ->
        EditStop(rows.getOrNull(idx) ?: Stop("",UNKNOWN_BAGS),true,idx<rows.size,saving,null,{editing=null}){value,_->
            input.rows=rows.toMutableList().apply {
                when {value==null->removeAt(idx);idx==size->add(value);else->set(idx,value.copy(addressEdited=true))}
            }
            input.count=input.rows.size.takeIf{it>0}?.toString().orEmpty()
            editing=null
            error=null
        }
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Сохранить заказы за ${shift.date}?")},
        text={ Text("${delivered.size} зак. · ${types.size} трасс · Region ${types.count{it==RouteType.REGION}}\nС чаевыми ${Money(estimate+tips).czkText()}"+
            (if(problem>0)"\nОсталось спорных строк · $problem. Проверь пакеты и совпадения." else "")+
            (if(minutes.size<delivered.size)"\nНе у всех доставок считано время. Проверь день и порядок." else "")) },
        confirmButton={ TextButton(onClick={
            confirm=false;saving=true
            scope.launch {
                try{input.confirmDay(repo.trips,shift.id,groups);onHome()}
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){error=e.message ?: "Не удалось записать историю."}
                finally{saving=false}
            }
        }){Text("Сохранить")} },dismissButton={TextButton(onClick={confirm=false}){Text("Назад")}})
    if (erase) AlertDialog(onDismissRequest={erase=false},title={Text("Убрать несохранённую историю?")},
        text={Text("Список из ${rows.size} заказов придётся считать заново.")},
        confirmButton={TextButton(onClick={
            erase=false;saving=true
            scope.launch {
                try{input.discardPlan(repo.trips,shift.id);onHome()}
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:Exception){error="Не удалось убрать черновик."}
                finally{saving=false}
            }
        }){Text("Убрать")}},dismissButton={TextButton(onClick={erase=false}){Text("Назад")}})
}
