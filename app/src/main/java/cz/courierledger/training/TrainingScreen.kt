package cz.courierledger.training

import android.app.DatePickerDialog
import android.app.TimePickerDialog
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.db.Warehouse
import cz.courierledger.settings.AppSettings
import java.time.LocalDate
import java.time.LocalTime

internal val orange = Color(0xFFFF8049)
internal val mint = Color(0xFF66E6BA)
internal val sky = Color(0xFF90C3FF)
internal val gray = Color(0xFFB2BBC9)
internal val outline = Color(0xFF303640)
internal val dark = Color(0xFF0B0D11)
internal val raised = Color(0xFF191C22)
internal val corners = RoundedCornerShape(18.dp)
internal val smallCorners = RoundedCornerShape(12.dp)

@Composable
internal fun TrainingCard(
    modifier: Modifier = Modifier,
    tone: Color = outline,
    body: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxWidth().clip(corners).background(raised).border(1.dp,tone,corners)
        .padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=body)
}

@Composable
internal fun KLabel(value:String, tint:Color = gray) {
    Text(value,color=tint,fontWeight=FontWeight.Bold,fontSize=12.sp,lineHeight=17.sp,letterSpacing=.6.sp)
}

@Composable
internal fun KText(value:String, tint:Color = gray) {
    Text(value,color=tint,fontSize=14.sp,lineHeight=20.sp)
}

@Composable
internal fun KButton(label:String, icon: ImageVector, enabled:Boolean=true, action:()->Unit) {
    Button(onClick=action,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),
        shape=smallCorners,contentPadding=PaddingValues(horizontal=10.dp,vertical=12.dp)) {
        Icon(icon,null,Modifier.size(21.dp))
        Spacer(Modifier.width(8.dp))
        Text(label,fontSize=16.sp,lineHeight=20.sp,fontWeight=FontWeight.Bold)
    }
}

@Composable
private fun Jump(label:String, icon: ImageVector, action:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(smallCorners).background(Color(0xFF22262D)).clickable(onClick=action)
        .heightIn(min=54.dp).padding(horizontal=14.dp,vertical=10.dp),
        horizontalArrangement=Arrangement.spacedBy(11.dp),verticalAlignment=Alignment.CenterVertically) {
        Icon(icon,null,tint=orange,modifier=Modifier.size(21.dp))
        Text(label,Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.SemiBold)
        Icon(Icons.Rounded.ChevronRight,null,tint=gray,modifier=Modifier.size(20.dp))
    }
}

private enum class Page(val title: String) {
    LIST("Школение"), FORM("Ученик"), RECORD("Запись обучения"), GUIDE("Гид для Školitel")
}

// Keep the version the trainer actually saw, even if a refresh finishes during editing.
private data class LessonChange(val original: Session, val form: SessionForm?)

@Composable
fun TrainingScreen(uid:String, owner:Boolean, initialName:String, manager:cz.courierledger.security.LicenseManager, onBack:()->Unit) {
    key(uid) {
        val context = LocalContext.current
        val store = remember { TrainingStore(context,uid) }
        val list = rememberLazyListState()
        var page by remember { mutableStateOf(Page.LIST) }
        var chosen by remember { mutableStateOf<String?>(null) }
        var editing by remember { mutableStateOf<Session?>(null) }
        var change by remember { mutableStateOf<LessonChange?>(null) }
        var askPin by remember { mutableStateOf(false) }
        var examVariant by remember { mutableStateOf<Int?>(null) }
        val exam = examVariant != null
        val selected = chosen?.let { store.entries[it] }
        LaunchedEffect(store) { store.open() }
        DisposableEffect(store) { onDispose { manager.closeTraining();store.detach() } }

        fun showList() {
            chosen=null
            editing=null
            change=null
            askPin=false
            examVariant=null
            page=Page.LIST
        }
        if ((chosen!=null && selected==null) || (exam && selected?.variant!=examVariant)) {
            // A removed record must never dismiss the protected exam into an unlocked app.
            LaunchedEffect(Unit) {
                if (exam) manager.closeTraining()
                showList()
                Toast.makeText(context,"Запись изменилась или больше недоступна.",Toast.LENGTH_SHORT).show()
            }
        } else {
            fun back() {
                when {
                    page==Page.LIST -> onBack()
                    page==Page.FORM && editing!=null -> { editing=null; page=Page.RECORD }
                    else -> showList()
                }
            }
            BackHandler(onBack=::back)
            Column(Modifier.fillMaxSize().background(dark).imePadding().padding(horizontal=16.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick=::back) { Icon(Icons.Rounded.ArrowBack,"Назад") }
                    Text(page.title,Modifier.weight(1f),fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight.Bold)
                    if (page == Page.LIST || page == Page.RECORD) IconButton(onClick=store::refresh,enabled=!store.loading) {
                        Icon(Icons.Rounded.Refresh,"Обновить")
                    }
                }
                if (store.localError) KText("Не все данные доступны на телефоне. Проверь синхронизацию перед выходом.",MaterialTheme.colorScheme.error)
                if (store.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else when (page) {
                    Page.LIST -> Records(store,list,add={ chosen=null; page=Page.FORM },
                        show={ chosen=it.id; page=Page.RECORD },guide={ page=Page.GUIDE })
                    Page.GUIDE -> CoachGuide(store,owner)
                    Page.FORM -> SessionEditor(editing,initialName) { form ->
                        val original=editing
                        if (original!=null) {
                            change=LessonChange(original,form.trimmed())
                        } else if (chosen==null && page==Page.FORM) {
                            chosen=store.add(form).id
                            page=Page.RECORD
                        }
                    }
                    Page.RECORD -> if (selected != null) Record(selected,store,
                        edit={ editing=selected; page=Page.FORM },
                        remove={ change=LessonChange(selected,null) },start={ askPin=true })
                }
            }
            change?.let { request ->
                ConfirmLessonChange(request,store,cancel={ change=null }) {
                    if (change===request) {
                        if (request.form==null) showList()
                        else { change=null; editing=null; page=Page.RECORD }
                        Toast.makeText(context,if (request.form==null) "Запись удалена" else "Изменения сохранены",Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (askPin && selected != null) TrainingPin("Подтверди запуск теста",cancel={ askPin=false }) {
                askPin=false
                val row=store.entries[selected.id]
                if (row!=null && row.score==null) {
                    if(manager.startExamGuard()) {
                        if (row.variant==null) store.put(row.begin())
                        examVariant=store.entries[row.id]?.variant
                    } else Toast.makeText(context,"Не удалось защитить вход. Повтори попытку.",Toast.LENGTH_LONG).show()
                }
            }
            if (exam && selected?.variant!=null) ExamDialog(selected,store) { manager.finishExamGuard(); examVariant=null }
        }
    }
}

@Composable
private fun ConfirmLessonChange(request: LessonChange, store: TrainingStore, cancel:()->Unit, saved:()->Unit) {
    val original=request.original
    val deleting=request.form==null
    var reason by remember(request) { mutableStateOf("") }
    var waiting by remember(request) { mutableStateOf(false) }
    var failure by remember(request) { mutableStateOf<String?>(null) }
    val clean=reason.trim()
    val valid=clean.length in 1..500 && clean.any { it.isLetterOrDigit() }
    val latest=store.entries[original.id]
    val stale=latest!=original || original.pending
    val date=LocalDate.parse(original.form.date).format(trainingDate)
    AlertDialog(
        onDismissRequest={ if (!waiting) cancel() },
        title={ Text(if (deleting) "Удалить запись обучения?" else "Подтвердить изменения") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("${original.form.studentName}  ·  $date",fontWeight=FontWeight.Bold)
                if (deleting) KText("Запись исчезнет с телефона. Владелец увидит причину и сможет восстановить карточку и балл. Отдельные ответы и незавершённый прогресс удалятся с телефона.")
                else KText("Владелец увидит данные до и после изменения, а также причину. Он сможет вернуть предыдущую версию. Вариант и балл теста сохранятся.")
                OutlinedTextField(reason,{ reason=it; failure=null },
                    Modifier.fillMaxWidth(),enabled=!waiting,minLines=2,maxLines=5,
                    label={ Text(if (deleting) "Причина удаления" else "Причина изменения") },
                    supportingText={ Text("Обязательно  ·  ${clean.length}/500") },
                    isError=reason.isNotEmpty() && !valid)
                when {
                    waiting -> KText("Ждём подтверждения сервера…",mint)
                    stale -> KText("Запись изменилась. Вернись к списку и открой её снова.",MaterialTheme.colorScheme.error)
                    failure!=null -> KText(failure.orEmpty(),MaterialTheme.colorScheme.error)
                    reason.isNotEmpty() && !valid -> KText("Укажи причину словами, до 500 символов.",MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton={
            Button(enabled=valid && !stale && !waiting,
                colors=if (deleting) ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error,
                    contentColor=MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
                onClick={
                    if (!waiting && valid && store.entries[original.id]==original && !original.pending) {
                        waiting=true
                        failure=null
                        store.change(original,request.form,clean) { error ->
                            if (error==null) saved()
                            else { waiting=false; failure=error }
                        }
                    }
                }) { Text(if (deleting) "Удалить" else "Сохранить") }
        },
        dismissButton={ TextButton(onClick=cancel,enabled=!waiting) { Text("Отмена") } }
    )
}

@Composable
private fun Records(store: TrainingStore, list: LazyListState, add:()->Unit, show:(Session)->Unit, guide:()->Unit) {
    val lessons = store.entries.values.sortedByDescending { it.createdAt }
    val pending = lessons.count { it.pending }
    LazyColumn(Modifier.fillMaxSize(),state=list,verticalArrangement=Arrangement.spacedBy(12.dp),
        contentPadding=PaddingValues(top=6.dp,bottom=28.dp)) {
        item {
            Column(Modifier.fillMaxWidth().clip(corners).background(Brush.linearGradient(
                listOf(Color(0xFF40251C),raised,Color(0xFF1C222C)))).border(1.dp,Color(0xFF583328),corners)
                .padding(17.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.School,null,Modifier.size(23.dp),orange)
                    KLabel("ŠKOLITEL    /    ČEŠTINA  A2",orange)
                }
                Text("Тест для ученика",fontSize=23.sp,fontWeight=FontWeight.Bold)
                KText("100 вариантов · 20 вопросов\n10 простых, 7 средних и 3 с письменным ответом")
                KButton("Добавить ученика",Icons.Rounded.PersonAdd,action=add)
            }
        }
        item { Jump("Обучение для Školitel",Icons.Rounded.MenuBook,guide) }
        if (store.networkError || pending>0) item {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    KText(if (pending>0) "Ожидают отправки · $pending" else "Сервер недоступен. Показаны записи телефона.",orange)
                }
                TextButton(onClick=store::refresh) { Text("Повторить") }
            }
        }
        item { KLabel("МОИ ОБУЧЕНИЯ   ·   ${lessons.size}") }
        if (lessons.isEmpty()) item {
            TrainingCard { KText("Здесь сохраняются ученики, незавершённые тесты и результаты. Для каждого дня создай отдельную запись.") }
        }
        items(lessons,key={ it.id }) { row ->
            TrainingCard(Modifier.clip(corners).clickable { show(row) }) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(row.form.studentName,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=17.sp)
                    KLabel(when {
                        row.score!=null -> "${row.score}/20"
                        row.variant!=null -> "${row.progress}/20 · пауза"
                        else -> "К тесту"
                    },if (row.score!=null) mint else orange)
                    Icon(Icons.Rounded.ChevronRight,null,tint=gray,modifier=Modifier.size(17.dp))
                }
                KText("${LocalDate.parse(row.form.date).format(trainingDate)}  ·  ${row.form.start}  ·  ${row.form.cycle}\n${row.form.warehouse}  ·  Колец ${row.form.rounds}")
            }
        }
    }
}

@Composable
private fun SessionEditor(current: Session?, initialName: String, onSave:(SessionForm)->Unit) {
    val context = LocalContext.current
    val warehouses = remember { listOf("Praha – Liboc","Chrášťany","Horní Počernice","Opatovice nad Labem") }
    var form by remember {
        val wh=when(AppSettings(context).defaultWarehouse) {
            Warehouse.LIBOC -> warehouses[0]
            Warehouse.CHRASTANY -> warehouses[1]
            Warehouse.HORNI_POCERNICE -> warehouses[2]
        }
        mutableStateOf(current?.form ?: SessionForm(trainerName=initialName.trim(),warehouse=wh))
    }
    var attempted by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val date = LocalDate.parse(form.date)
    val time = LocalTime.parse(form.start)
    val error = form.error() ?: if (current!=null && form.trimmed()==current.form.trimmed())
        "Данные не изменились. Исправь хотя бы одно поле." else null
    Column(Modifier.verticalScroll(rememberScrollState()).padding(top=6.dp,bottom=28.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TrainingCard {
            KLabel("01    /    УЧАСТНИКИ",orange)
            OutlinedTextField(form.studentName,{ form=form.copy(studentName=it.take(100)) },
                Modifier.fillMaxWidth(),label={ Text("Имя и фамилия ученика") },singleLine=true)
            OutlinedTextField(form.trainerName,{ form=form.copy(trainerName=it.take(100)) },
                Modifier.fillMaxWidth(),label={ Text("Твои имя и фамилия") },singleLine=true)
        }
        TrainingCard {
            KLabel("02    /    ДАТА И СКЛАД",orange)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick={
                    DatePickerDialog(context,{ _,year,month,day ->
                        form=form.copy(date=LocalDate.of(year,month+1,day).toString())
                    },date.year,date.monthValue-1,date.dayOfMonth).show()
                },modifier=Modifier.weight(1.2f),shape=smallCorners,contentPadding=PaddingValues(8.dp)) {
                    Column { KLabel("Дата"); Text(date.format(trainingDate)) }
                }
                OutlinedButton(onClick={
                    TimePickerDialog(context,{ _,hour,minute ->
                        form=form.copy(start=LocalTime.of(hour,minute).format(trainingTime))
                    },time.hour,time.minute,true).show()
                },modifier=Modifier.weight(1f),shape=smallCorners,contentPadding=PaddingValues(8.dp)) {
                    Column { KLabel("Начало"); Text(form.start) }
                }
            }
            Box {
                OutlinedTextField(form.warehouse,{ form=form.copy(warehouse=it.take(60)) },Modifier.fillMaxWidth(),
                    label={ Text("Склад") },singleLine=true,trailingIcon={
                        IconButton(onClick={ menu=true }) { Icon(Icons.Rounded.ArrowDropDown,"Выбрать склад") }
                    })
                DropdownMenu(expanded=menu,onDismissRequest={ menu=false }) {
                    warehouses.forEach { wh ->
                        DropdownMenuItem(text={ Text(wh) },onClick={ form=form.copy(warehouse=wh); menu=false })
                    }
                }
            }
        }
        TrainingCard {
            KLabel("03    /    КОЛЬЦА ЗА ДЕНЬ",orange)
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                listOf("OT","REG").forEach { kind ->
                    val selected=form.cycle==kind
                    val tone=if (selected) orange else gray
                    Row(Modifier.weight(1f).clip(smallCorners).background(tone.copy(alpha=.09f))
                        .border(1.dp,if (selected) orange else outline,smallCorners)
                        .clickable { form=form.copy(cycle=kind) }.padding(14.dp),
                        horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                        if (selected) Icon(Icons.Rounded.Check,null,Modifier.size(18.dp),tone)
                        Text("  $kind",fontWeight=FontWeight.Bold,color=tone)
                    }
                }
            }
            OutlinedTextField(form.rounds,{ value -> form=form.copy(rounds=value.filter { it in '0'..'9' }.take(2)) },
                modifier=Modifier.fillMaxWidth(),label={ Text("Проехали вместе") },
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
            KText("За день с этим учеником. До первого выезда укажи 0.")
        }
        KText("Данные обучения и итоговый балл будут доступны владельцу KurierX. Тексты ответов остаются на этом телефоне.")
        if (attempted && error!=null) KText(error,MaterialTheme.colorScheme.error)
        KButton(if (current==null) "Сохранить ученика" else "Указать причину изменения",Icons.Rounded.Check) {
            attempted=true
            if (error==null) onSave(form)
        }
    }
}

@Composable
private fun Record(row: Session, store: TrainingStore, edit:()->Unit, remove:()->Unit, start:()->Unit) {
    val date=LocalDate.parse(row.form.date).format(trainingDate)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top=6.dp,bottom=28.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TrainingCard {
            KLabel("$date    /    ${row.form.start}",orange)
            Text(row.form.studentName,fontWeight=FontWeight.Bold,fontSize=23.sp)
            KText("${row.form.warehouse}  ·  ${row.form.cycle}  ·  Колец ${row.form.rounds}")
            HorizontalDivider(color=outline)
            KText("Školitel    ${row.form.trainerName}")
            if (row.pending) {
                KText("Изменить или удалить запись можно после синхронизации.",orange)
                TextButton(onClick=store::refresh) { Text("Ожидает отправки · Повторить") }
            } else {
                KText("Синхронизировано",mint)
                Jump("Изменить данные",Icons.Rounded.Edit,edit)
                TextButton(onClick=remove,colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)) {
                    Icon(Icons.Rounded.DeleteOutline,null,Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Удалить запись")
                }
            }
        }
        if (row.score==null) {
            TrainingCard {
                KLabel("ČEŠTINA    /    A2",sky)
                if (row.variant==null) {
                    Text("Готов к тесту?",fontWeight=FontWeight.Bold,fontSize=20.sp)
                    KText("После ввода PIN откроется один из 100 вариантов. Только тогда передай телефон ученику.")
                } else {
                    Text("Вариант ${row.variant} · ${row.progress}/20",fontWeight=FontWeight.Bold,fontSize=20.sp)
                    KText("Продолжить можно с первого пропущенного вопроса. Вариант останется прежним.")
                }
                KText("Для выхода из теста верни телефон себе и снова введи PIN.")
                KButton(if (row.variant==null) "Сгенерировать тест" else "Продолжить тест",Icons.Rounded.Lock,action=start)
            }
        } else {
            TrainingCard(tone=mint.copy(alpha=.45f)) {
                KLabel("ВАРИАНТ ${row.variant}    /    РЕЗУЛЬТАТ",mint)
                Text("${row.score} / 20   ·   ${row.score*5} %",fontSize=25.sp,fontWeight=FontWeight.Bold)
                if (row.progress==20) {
                    val questions=remember(row.variant) { CzechExam.variant(requireNotNull(row.variant)) }
                    Level.entries.forEach { level ->
                        val indexes=questions.indices.filter { questions[it].level==level }
                        val count=indexes.count { questions[it].correct(row.answers[it]) }
                        KText("${level.title}    ·    $count / ${indexes.size}")
                    }
                    questions.forEachIndexed { index,question ->
                        val answer=row.answers[index]
                        if (!question.correct(answer)) {
                            HorizontalDivider(color=outline)
                            Text("${index+1}. ${question.prompt}",fontWeight=FontWeight.SemiBold)
                            KText("Ответ    $answer",orange)
                            KText("Пример    ${question.example}",mint)
                        }
                    }
                } else KText("Подробные ответы доступны на том телефоне, где пройден тест.")
            }
        }
    }
}

@Composable
private fun CoachGuide(store: TrainingStore, owner:Boolean) {
    val context=LocalContext.current
    val links=store.links
    var editing by remember { mutableStateOf(false) }
    fun open(url:String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
            .onFailure { Toast.makeText(context,"Не удалось открыть ссылку",Toast.LENGTH_SHORT).show() }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top=6.dp,bottom=28.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TrainingCard {
            KLabel("МАТЕРИАЛЫ НАСТАВНИКА",orange)
            if (links.notes.isNotBlank()) Text(links.notes)
            if (links.formUrl.isNotBlank()) Jump("Открыть анкету",Icons.Rounded.OpenInNew) { open(links.formUrl) }
            if (links.guideUrl.isNotBlank()) Jump("Открыть инструкцию",Icons.Rounded.OpenInNew) { open(links.guideUrl) }
            if (store.configError) TextButton(onClick=store::refresh) { Text("Ссылки недоступны · Повторить") }
            else if (links.formUrl.isBlank() && links.guideUrl.isBlank()) KText("Владелец ещё не добавил ссылки на форму и инструкцию.")
            if (owner) Jump("Настроить материалы",Icons.Rounded.Edit) { editing=true }
        }
        listOf(
            "01    /    ДО ВЫЕЗДА" to "Нажми «Добавить ученика». В первом поле укажи имя и фамилию ученика, во втором проверь свои. Для повторного дня с тем же человеком создай новую запись.",
            "02    /    СМЕНА" to "Выбери фактическую дату и время начала обучения. Проверь склад. Если его нет в списке, напиши название вручную. Выбери OT или REG по типу кольца на рабочем телефоне.",
            "03    /    НА МАРШРУТЕ" to "Покажи загрузку и сверку количества заказов. Попробуйте вместе найти адрес, проверить имя и пакеты, связаться с клиентом и уточнить оплату. В конце проверьте историю доставок.",
            "04    /    ПЕРЕД ТЕСТОМ" to "Укажи общее число колец с учеником за этот день. Открой сохранённую запись и нажми «Изменить данные», если число изменилось. Нажми «Сгенерировать тест» и сам введи PIN.",
            "05    /    ČEŠTINA A2" to "Передай телефон ученику. Для 17 вопросов выбери один ответ. В последних трёх нужен короткий ответ по-чешски. Диакритика и регистр не влияют на балл. Каждый верный ответ даёт 1 балл.",
            "06    /    ПОСЛЕ ТЕСТА" to "Попроси вернуть телефон. Нажми «Předat školiteli», введи PIN и разберите ошибки вместе. Если есть внешняя анкета, внеси в неё данные записи, номер варианта и результат из 20. Отправка в Google Формы вручную."
        ).forEach { (title,text) ->
            TrainingCard { KLabel(title,orange); KText(text) }
        }
    }
    if (owner && editing) EditLinks(store) { editing=false }
}

@Composable
private fun EditLinks(store: TrainingStore, close:()->Unit) {
    var data by remember { mutableStateOf(store.links) }
    var waiting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest=close,title={ Text("Материалы Školitel") },text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            KText("Наставники увидят обновление при следующем открытии раздела. Оставь поле пустым, чтобы убрать ссылку.")
            OutlinedTextField(data.formUrl,{ data=data.copy(formUrl=it.take(2048)) },label={ Text("Google Форма · https://") },singleLine=true,enabled=!waiting)
            OutlinedTextField(data.guideUrl,{ data=data.copy(guideUrl=it.take(2048)) },label={ Text("Инструкция · https://") },singleLine=true,enabled=!waiting)
            OutlinedTextField(data.notes,{ data=data.copy(notes=it.take(2000)) },label={ Text("Что заполнить в форме") },minLines=3,enabled=!waiting)
            if (!data.cleaned().valid()) KText("Проверь ссылки. Нужен полный адрес с https://",orange)
            if (waiting) KText("Ожидаем подтверждения сервера. Это окно можно закрыть.")
            if (error) KText("Не удалось сохранить. Проверь соединение и права.",orange)
        }
    },confirmButton={
        Button(onClick={ waiting=true; error=false; store.setLinks(data.cleaned()) { ok ->
            waiting=false; error=!ok; if (ok) close()
        } },enabled=data.cleaned().valid() && !waiting) { Text("Сохранить") }
    },dismissButton={ TextButton(onClick=close) { Text("Закрыть") } })
}
