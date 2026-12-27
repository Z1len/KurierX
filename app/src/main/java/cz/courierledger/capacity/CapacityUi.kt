package cz.courierledger.capacity

import android.Manifest
import android.os.Build
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.firebase.firestore.*
import com.google.android.gms.tasks.Tasks
import cz.courierledger.addresses.currentUid
import cz.courierledger.db.Warehouse
import cz.courierledger.domain.CourierRepository
import cz.courierledger.security.RemoteProfile
import cz.courierledger.security.KURIERX_OWNER_UID
import cz.courierledger.settings.AppSettings
import cz.courierledger.ui.legacyOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import java.time.*
import java.time.format.DateTimeFormatter

internal const val CAPACITY_URL="https://z1len.github.io/KurierX/capacity.html"
private fun mm(n:Int)="%02d:%02d".format(n/60,n%60)
private val warehouses=mapOf(Warehouse.LIBOC to "Liboc",Warehouse.CHRASTANY to "Chrášťany",Warehouse.HORNI_POCERNICE to "Horní Počernice")

@Composable
internal fun CapacityLink(repo:CourierRepository,profile:RemoteProfile) {
    val context=LocalContext.current.applicationContext
    val store=remember(profile.uid){CapacityStore(profile.uid)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var data by remember(profile.uid){mutableStateOf<Map<String,Any?>?>(null)}
    var show by remember(profile.uid){mutableStateOf(false)}
    var closedThisVisit by remember(profile.uid){mutableStateOf(false)}
    fun missing()=data!=null&&(czechPhone(data?.get("phone") as? String ?: "")==null||contactEmail(data?.get("email") as? String ?: "")==null)
    DisposableEffect(profile.uid,lifecycle) {
        val listener=store.person.addSnapshotListener { d,e->if(currentUid()==profile.uid&&e==null){data=d?.data.orEmpty();if(missing()&&!closedThisVisit)show=true}}
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)closedThisVisit=false;if(event==Lifecycle.Event.ON_START&&missing()&&!closedThisVisit)show=true}
        lifecycle.addObserver(observer)
        onDispose{listener.remove();lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(profile.uid,profile.firstName,profile.lastName) {
        withContext(Dispatchers.IO){
            runCatching {Tasks.await(store.person.firestore.runTransaction{tx->
                val old=tx.get(store.person)
                if(!old.exists()){
                    val key=tx.get(FirebaseFirestore.getInstance().collection("activation_keys").document(profile.activationKeyId))
                    tx.set(store.person,mapOf("uid" to profile.uid,"firstName" to profile.firstName,"lastName" to profile.lastName,
                        "courierId" to profile.courierId,"phone" to "","email" to "","homeWarehouse" to AppSettings(context).defaultWarehouse.name,
                        "threeRings" to (key.getBoolean("threeRings")==true),"coordinator" to (key.getBoolean("coordinator")==true),
                        "status" to profile.status,"updatedAt" to FieldValue.serverTimestamp()))
                }
            })}
        }
    }
    LaunchedEffect(profile.uid,repo){
        callbackFlow<List<DocumentSnapshot>> {
            val listener=store.person.collection("months").orderBy(FieldPath.documentId(),Query.Direction.DESCENDING).limit(24)
                .addSnapshotListener {s,e->if(e==null&&s!=null&&!s.metadata.hasPendingWrites())trySend(s.documents)}
            awaitClose{listener.remove()}
        }.collectLatest { docs->
            for(d in docs) {
                val month=d.id;val rev=d.getLong("revision")?:continue
                val rows=runCatching{CapacityBlock.list(d.get("blocks"),month)}.getOrNull()?:continue
                while(currentCoroutineContext().isActive&&currentUid()==profile.uid)try{
                    withContext(Dispatchers.IO){repo.applyCapacityMonth(profile.uid,month,rev,rows,legacyOwner(context,profile.uid))}
                    break
                }catch(e:CancellationException){throw e}catch(_:Exception){delay(30000)}
            }
        }
    }
    DisposableEffect(profile.uid,lifecycle){
        val pref=context.getSharedPreferences("capacity-notices-"+profile.uid,Context.MODE_PRIVATE)
        var listener:ListenerRegistration?=null
        fun stop(){listener?.remove();listener=null}
        fun start(){if(listener!=null)return
            listener=store.person.collection("notices").orderBy("createdAt",Query.Direction.DESCENDING).limit(30).addSnapshotListener{snap,error->
                if(error==null&&currentUid()==profile.uid){
                    val unseen=snap?.documents.orEmpty().filter{!pref.getBoolean(it.id,false)}
                    unseen.firstOrNull()?.let{d->
                        capacityNotification(context,d.id,d.getString("title")?:"Изменение графика",
                            (d.getString("month")?.let{"Открой календарь · $it"}?:"Открой календарь KurierX")+(if(unseen.size>1)" · обновлений: ${unseen.size}" else ""))
                        val edit=pref.edit();unseen.forEach{edit.putBoolean(it.id,true)};edit.apply()
                    }
                }
            }
        }
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_START)start();if(event==Lifecycle.Event.ON_STOP)stop()}
        lifecycle.addObserver(observer);if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))start()
        onDispose{stop();lifecycle.removeObserver(observer)}
    }
    if(show)ContactDialog(profile,data.orEmpty(),onClose={show=false;closedThisVisit=true},optional=true)
}

@Composable
internal fun ContactDialog(profile:RemoteProfile,data:Map<String,Any?>,onClose:()->Unit,optional:Boolean=true) {
    val context=LocalContext.current;val scope=rememberCoroutineScope();val store=remember(profile.uid){CapacityStore(profile.uid)}
    var phone by remember(profile.uid){mutableStateOf((data["phone"] as? String).orEmpty().removePrefix("+420"))}
    var email by remember(profile.uid){mutableStateOf((data["email"] as? String).orEmpty())}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    AlertDialog(onDismissRequest={if(!busy&&optional)onClose()},title={Text("Контакты для координатора")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(if(optional)"Добавь телефон и почту, чтобы координатор мог связаться с тобой. Это напоминание можно закрыть." else "Укажи чешский телефон и email.")
        OutlinedTextField(phoneView(phone),{phone=it.filter(Char::isDigit).take(9)},prefix={Text("+420 ")},label={Text("Телефон · 9 цифр")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone))
        OutlinedTextField(email,{email=it.take(254)},label={Text("Email")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email))
        Text("Проверяется формат. Подтверждение SMS и принадлежности email не выполняется.",style=MaterialTheme.typography.bodySmall)
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(enabled=!busy,onClick={scope.launch{busy=true;try{store.contact(profile,phone,email,data["homeWarehouse"] as? String?:AppSettings(context).defaultWarehouse.name);onClose()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}finally{busy=false}}}){Text(if(busy)"Сохраняем…" else "Сохранить")}},
        dismissButton={if(optional)TextButton(enabled=!busy,onClick=onClose){Text("Позже")}})
}

@Composable
internal fun CapacityScreen(onBack:()->Unit) {
    val uid=currentUid();val context=LocalContext.current;val scope=rememberCoroutineScope()
    BackHandler(onBack=onBack)
    if(uid==null){Text("Войди в аккаунт");return}
    if(uid==KURIERX_OWNER_UID){Column(Modifier.padding(20.dp)) {TextButton(onClick=onBack){Text("‹ Назад")};Text("Планирование и демо",style=MaterialTheme.typography.headlineSmall);Text("Панель координатора открывается в браузере. Вход владельца даёт доступ ко всем складам и демо.");Button(onClick={context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(CAPACITY_URL)))}){Text("Открыть панель")}};return}
    val store=remember(uid){CapacityStore(uid)}
    var month by rememberSaveable(uid){mutableStateOf(YearMonth.now(ZoneId.of("Europe/Prague")).plusMonths(1).toString())}
    val ym=YearMonth.parse(month)
    var own by remember(uid,month){mutableStateOf<List<CapacityBlock>>(emptyList())}
    var selected by remember(uid,month){mutableStateOf(setOf<String>())}
    var person by remember(uid){mutableStateOf<Map<String,Any?>>(emptyMap())}
    var requests by remember(uid,month){mutableStateOf<List<DocumentSnapshot>>(emptyList())}
    var transfers by remember(uid){mutableStateOf<List<DocumentSnapshot>>(emptyList())}
    var config by remember(uid){mutableStateOf<Map<String,Any?>>(emptyMap())}
    var counts by remember(uid,month){mutableStateOf<Map<String,Any?>>(emptyMap())}
    var kind by remember{mutableStateOf("WORK")};var slot by remember{mutableIntStateOf(390)};var rings by remember{mutableIntStateOf(4)};var reason by remember{mutableStateOf("")}
    var coordinatorLogin by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)};var message by remember{mutableStateOf<String?>(null)}
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ }
    LaunchedEffect(Unit){if(Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)permissions.launch(Manifest.permission.POST_NOTIFICATIONS)}
    DisposableEffect(uid,month){
        fun error(e:FirebaseFirestoreException?){if(e!=null)message="Не удалось получить планирование. Проверь сеть или обратись к координатору."}
        val a=store.person.addSnapshotListener{d,e->error(e);if(d!=null)person=d.data.orEmpty()}
        val b=store.person.collection("months").document(month).addSnapshotListener{d,e->error(e);if(d?.exists()==true)runCatching{own=CapacityBlock.list(d.get("blocks"),month)}}
        val c=store.root.collection("requests").whereEqualTo("uid",uid).whereEqualTo("month",month).addSnapshotListener{s,e->error(e);if(s!=null)requests=s.documents.sortedByDescending{it.getTimestamp("createdAt")?.toDate()?.time?:0}}
        val d=store.root.collection("transfers").whereEqualTo("uid",uid).addSnapshotListener{s,e->error(e);if(s!=null)transfers=s.documents.filter{it.getString("status")=="PENDING"}}
        val f=store.root.collection("availability").document(month).addSnapshotListener{s,e->error(e);@Suppress("UNCHECKED_CAST") if(s!=null)counts=(s.get("counts") as? Map<String,Any?>).orEmpty()}
        val g=store.root.collection("config").addSnapshotListener{s,e->error(e);if(s!=null)config=s.documents.associate{it.id to it.data.orEmpty()}}
        onDispose{listOf(a,b,c,d,f,g).forEach{it.remove()}}
    }
    val home=(person["homeWarehouse"] as? String)?:"LIBOC"
    @Suppress("UNCHECKED_CAST")
    fun dayRule(date:String):Map<String,Any?> {
        val w=config[home] as? Map<String,Any?> ?: return emptyMap()
        return ((w["dates"] as? Map<*,*>)?.get(date) as? Map<String,Any?>)
            ?:((w["weekdays"] as? Map<*,*>)?.get((LocalDate.parse(date).dayOfWeek.value).toString()) as? Map<String,Any?>).orEmpty()
    }
    @Suppress("UNCHECKED_CAST")
    fun full(date:String):Boolean {
        val slots=dayRule(date)["slots"] as? List<Map<String,Any?>> ?: return true
        val s=slots.firstOrNull{(it["start"] as? Number)?.toInt()==slot}?:return true
        val limit=s["limit"] as? Number ?: return false
        val c=counts[home+"|"+date] as? Map<String,Any?>
        val used=((c?.get("times") as? Map<*,*>)?.get(slot.toString()) as? Number)?.toInt()?:0
        return used>=limit.toInt()
    }
    if(coordinatorLogin)CoordinatorLogin(person["email"] as? String?:"",onClose={coordinatorLogin=false})
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item{TextButton(onClick=onBack){Text("‹ К календарю")};Text("Запросить блоки",style=MaterialTheme.typography.headlineSmall);Text("Основной склад · "+(runCatching{warehouses[Warehouse.valueOf(home)]}.getOrNull()?:home));Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){OutlinedButton(onClick={month=ym.minusMonths(1).toString()}){Text("‹ Месяц")};Text(month,Modifier.padding(top=12.dp));OutlinedButton(onClick={month=ym.plusMonths(1).toString()}){Text("Месяц ›")}}}
        item{Text(if(initialPlanning(ym))"Пожелания на следующий месяц принимаются до конца 20-го по чешскому времени." else "Запрос на изменение. Решение принимает координатор.");Text("Заявка не бронирует место автоматически. Важный выходной учитывается с высоким приоритетом, но не гарантируется.",style=MaterialTheme.typography.bodySmall);message?.let{Text(it,color=MaterialTheme.colorScheme.primary)}}
        item{Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){TextButton(onClick={selected=(1..ym.lengthOfMonth()).map{ym.atDay(it).toString()}.toSet()}){Text("Весь месяц")};TextButton(onClick={selected=emptySet()}){Text("Снять выбор")}}}
        items((1..ym.lengthOfMonth()).toList().chunked(7)){week->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
            week.forEach{n->val date=ym.atDay(n).toString();val assigned=own.firstOrNull{it.date==date};FilterChip(date in selected,{selected=if(date in selected)selected-date else selected+date},label={Column{Text(n.toString());if(assigned!=null)Text(mm(assigned.start),style=MaterialTheme.typography.labelSmall);if(kind=="WORK"&&full(date))Text("Нет мест",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelSmall)}},modifier=Modifier.weight(1f))}
        }}
        if(person["coordinator"]==true)item{OutlinedButton(onClick={coordinatorLogin=true}){Text("Веб-доступ координатора")}}
        item{Text("Выбрано дат · ${selected.size}");Column{
            listOf("WORK" to "Хочу рабочий блок","OFF" to "Предпочитаю выходной","IMPORTANT" to "Очень нужен выходной","CLEAR" to "Убрать пожелание").forEach{(key,title)->FilterChip(kind==key,{kind=key},{Text(title)})}
            if(kind=="WORK"){
                Text("Начало блока")
                (listOf(300,330,360,390,420,450)+(1..ym.lengthOfMonth()).flatMap{n->(dayRule(ym.atDay(n).toString())["slots"] as? List<*>)?.mapNotNull{((it as? Map<*,*>)?.get("start") as? Number)?.toInt()}?:emptyList()}).distinct().sorted().chunked(3).forEach{times->Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){times.forEach{t->FilterChip(slot==t,{slot=t;if(t!=390)rings=4},{Text(mm(t))})}}}
                if(person["threeRings"]==true&&slot==390)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(4,3).forEach{r->FilterChip(rings==r,{rings=r},{Text("$r кольца")})}}
            }
            OutlinedTextField(reason,{reason=it.take(600)},label={Text(if(kind=="IMPORTANT")"Причина · обязательно" else "Комментарий")},modifier=Modifier.fillMaxWidth(),minLines=2)
            if(kind=="WORK"&&selected.any(::full))Text("На части дат время заполнено. Укажи причину: координатор рассмотрит исключение.",color=MaterialTheme.colorScheme.error)
            Button(enabled=!busy&&selected.isNotEmpty(),modifier=Modifier.fillMaxWidth(),onClick={scope.launch{busy=true;try{
                check(kind!="IMPORTANT"||reason.isNotBlank()){ "Укажи причину важного выходного" }
                check(kind!="WORK"||selected.none(::full)||reason.isNotBlank()){ "Укажи причину запроса на заполненное время" }
                check(rings!=3||(person["threeRings"]==true&&slot==390)){"Этот блок недоступен"}
                val days=selected.sorted().map{date->mapOf<String,Any>("date" to date,"kind" to kind,"start" to slot,"rings" to rings,"reason" to reason.trim())}
                store.request(ym,days,home);selected=emptySet();reason="";message="Заявка отправлена. Текущий график пока не меняется."
            }catch(e:CancellationException){throw e}catch(e:Exception){message=e.message}finally{busy=false}}}){Text(if(busy)"Отправляем…" else "Отправить запрос")}
        }}
        if(transfers.isNotEmpty())item{Text("Предложения другого склада",style=MaterialTheme.typography.titleLarge)}
        items(transfers,key={it.id}){p->ElevatedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp)){
            Text("Предложен перевод · ${p.getString("month")}")
            @Suppress("UNCHECKED_CAST") val rows=p.get("after") as? List<Map<String,Any?>>
            Text(rows.orEmpty().joinToString("\n"){"${it["date"]} · ${mm((it["start"] as? Number)?.toInt()?:0)} · ${it["warehouse"]}"})
            Text("Пока ты не согласился, исходный график сохранён.",style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(true to "Подтвердить",false to "Отклонить").forEach{(accept,title)->TextButton(enabled=!busy,onClick={scope.launch{busy=true;try{store.respond(p.id,accept);message=if(accept)"Перевод подтверждён" else "Предложение отклонено"}catch(e:CancellationException){throw e}catch(e:Exception){message=e.message}finally{busy=false}}}){Text(title)}}}
        }}}
        item{Text("Мои заявки",style=MaterialTheme.typography.titleLarge)}
        items(requests,key={it.id}){r->ElevatedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp)){
            val status=r.getString("status")?:"PENDING"
            Text(when(status){"APPROVED"->"Одобрена";"ADJUSTED"->"Рассмотрена · есть изменения";"REJECTED"->"Отклонена";"WITHDRAWN"->"Отозвана";else->"Ожидает решения"})
            val days=decodeCapacityDays(r.get("days"))
            Text(days.joinToString("\n"){d->d["date"].toString()+" · "+when(d["kind"]){"WORK"->mm((d["start"] as? Number)?.toInt()?:0)+" · ${d["rings"]} кольца";"IMPORTANT"->"Очень нужен выходной";"OFF"->"Предпочитаю выходной";else->"Убрать пожелание"}+(d["reason"] as? String)?.takeIf{it.isNotBlank()}?.let{" · $it"}.orEmpty()})
            r.getString("comment")?.let{Text(it)}
            if(status=="PENDING")TextButton(enabled=!busy,onClick={scope.launch{busy=true;try{store.withdraw(r.id)}catch(e:CancellationException){throw e}catch(e:Exception){message=e.message}finally{busy=false}}}){Text("Отозвать запрос")}
        }}}
    }
}

@Composable
private fun CoordinatorLogin(initialEmail:String,onClose:()->Unit){
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var email by remember{mutableStateOf(initialEmail)};var password by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    val user=com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
    val linked=user?.providerData?.any{it.providerId=="password"}==true
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("Панель координатора")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(if(linked)"Открой панель и войди со своим email и паролем." else "Создай email-вход для своего аккаунта. Права и календарь сохранятся. Этот пароль понадобится для входа с компьютера.")
        if(!linked){OutlinedTextField(email,{email=it.take(254)},label={Text("Email")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email));OutlinedTextField(password,{password=it},label={Text("Новый пароль · от 6 символов")},singleLine=true,visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())}
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(enabled=!busy,onClick={scope.launch{busy=true;try{
        if(!linked){val mail=requireNotNull(contactEmail(email)){"Проверь email"};require(password.length>=6){"Пароль от 6 символов"};withContext(Dispatchers.IO){Tasks.await(requireNotNull(user).linkWithCredential(com.google.firebase.auth.EmailAuthProvider.getCredential(mail,password)))}}
        context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(CAPACITY_URL)));onClose()
    }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}finally{busy=false}}}){Text(if(busy)"Подключаем…" else if(linked)"Открыть панель" else "Создать вход")}},dismissButton={TextButton(enabled=!busy,onClick=onClose){Text("Закрыть")}})
}
