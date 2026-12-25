package cz.courierledger.ui

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.google.firebase.firestore.*
import cz.courierledger.addresses.AddressHints
import cz.courierledger.addresses.currentUid
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import java.time.YearMonth
import java.security.MessageDigest

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal data class PlanRequest(val id: String, val month: YearMonth)

internal data class ShareBatch(val routes: List<RouteEntity>, val orders: List<SharedDelivery>,
    val blocks: List<CalendarEntryEntity>, val request: PlanRequest?) {
    fun completedBy(uid: String): PlanRequest? = request?.takeIf { req ->
        blocks.any { it.accountUid==uid && it.deletedAt==null && it.source==DataSource.IMPORT && it.importRequestId==req.id &&
            it.date.startsWith(req.month.toString()+"-") }
    }

    // Only attributed rows. Screenshots, private notes and device credentials never enter a document.
    fun documents(uid: String): Map<String,Map<String,Any?>> = buildMap {
        val byRoute = orders.groupBy { it.order.routeId }
        for(r in routes) {
            if (r.accountUid!=uid || r.deletedAt!=null || !r.confirmed) continue
            val stops = byRoute[r.id].orEmpty().filter { it.order.deletedAt==null }.map { row ->
                val o = row.order
                linkedMapOf("name" to (row.firstName+" "+row.lastName).trim(), "address" to o.rawAddress,
                    "hash" to AddressHints.id(o.rawAddress), "packages" to o.packages, "tipHellers" to o.tipHellers,
                    "cargo" to o.cargo,"lat" to o.latitude,"lon" to o.longitude,
                    "floor" to o.deliveryFloor, "window" to o.deliveryWindow)
            }
            put("rings/"+r.id, linkedMapOf("uid" to uid, "date" to r.routeDate, "type" to r.routeType.name,
                "warehouse" to r.warehouse.name, "routeId" to r.id.toString(), "startedAt" to r.startedAt,
                "finishedAt" to r.finishedAt, "orders" to stops))
        }
        for((month,rows) in blocks.filter { it.accountUid==uid && it.deletedAt==null }.groupBy { it.date.take(7) }) {
            put("months/"+month,linkedMapOf("uid" to uid,"month" to month,"blocks" to rows.map {
                linkedMapOf("date" to it.date,"warehouse" to it.warehouse.name,
                    "start" to it.plannedStartMinutes,"rings" to it.plannedRings)
            }))
        }
    }
}

private val sharingStatus=MutableStateFlow<Pair<String,String>?>(null)
private const val NOTICE="Владелец KurierX видит блоки календаря, завершённые кольца, имена и адреса клиентов, точки доставки, пакеты, этаж, время, карго и чаевые. Скриншоты, PIN и личные заметки остаются на телефоне."

@Composable
internal fun TeamStatus(uid:String) {
    val status by sharingStatus.collectAsState()
    Text("Рабочие данные",style=MaterialTheme.typography.titleMedium)
    Text(NOTICE,style=MaterialTheme.typography.bodySmall)
    Text(status?.takeIf { it.first==uid }?.second ?: "Синхронизация включена",style=MaterialTheme.typography.labelMedium)
}

// No plaintext copy of orders in preferences. Save a fingerprint only after server acknowledgement.
private suspend fun transmit(context:Context, uid:String, snapshot:ShareBatch) {
    check(currentUid()==uid)
    val db=FirebaseFirestore.getInstance()
    val prefs=context.getSharedPreferences("team_index_"+AddressHints.account(uid),Context.MODE_PRIVATE)
    val docs=snapshot.documents(uid)
    val done=snapshot.completedBy(uid)
    val version=docs.mapValues { (_,fields) ->
        android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256")
            .digest(JSONObject(fields).toString().toByteArray()),android.util.Base64.NO_WRAP)
    }
    val confirm=done?.let { "months/"+it.month }
    val names=(docs.keys + prefs.all.keys).filter { name ->
        name==confirm || prefs.getString(name,null)!=version[name]
    }
    val root=db.collection("operations").document(uid)
    for(group in names.chunked(40)) {
        currentCoroutineContext().ensureActive()
        check(currentUid()==uid)
        val change=prefs.edit()
        val batch=db.batch()
        for(name in group) {
            val ref=root.collection(name.substringBefore('/')).document(name.substringAfter('/'))
            val body=docs[name]
            if(body==null) { batch.delete(ref); change.remove(name) }
            else {
                batch.set(ref,body+("updatedAt" to FieldValue.serverTimestamp()))
                change.putString(name,version[name])
            }
        }
        if(done!=null && confirm!=null && confirm in group) {
            // A delayed acknowledgement must not finish a later request, even for the same month.
            batch.update(db.collection("teamRequests").document(uid), mapOf(
                "id" to done.id,"month" to done.month.toString(),"status" to "DONE",
                "completedAt" to FieldValue.serverTimestamp()))
        }
        // The SDK may persist a queued batch even if Android kills the app before the callback.
        // Leave a durable marker so a later edit or deletion always supersedes that batch.
        val sent=prefs.edit()
        group.forEach { sent.putString(it,"pending") }
        check(sent.commit())
        currentCoroutineContext().ensureActive()
        check(currentUid()==uid)
        suspendCancellableCoroutine<Unit> { continuation ->
            batch.commit().addOnCompleteListener { result ->
                if(continuation.isActive) {
                    if(result.isSuccessful) continuation.resume(Unit)
                    else continuation.resumeWithException(result.exception ?: IllegalStateException("Нет связи"))
                }
            }
        }
        check(change.commit())
    }
}

@OptIn(FlowPreview::class)
@Composable
internal fun TeamLink(repo:CourierRepository,uid:String,atHome:Boolean,
    showDialogs:Boolean,onOpen:(PlanRequest)->Unit): PlanRequest? {
    val context=LocalContext.current.applicationContext
    val prefs=remember(uid){context.getSharedPreferences("work_notice",Context.MODE_PRIVATE)}
    var first by remember(uid){mutableStateOf(!prefs.getBoolean(uid,false))}
    var current by remember(uid){mutableStateOf<PlanRequest?>(null)}
    DisposableEffect(uid){
        val reg=FirebaseFirestore.getInstance().collection("teamRequests").document(uid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { doc,error ->
                if(currentUid()==uid && error==null && doc?.metadata?.hasPendingWrites()!=true) current=runCatching {
                    if(doc?.getString("status")=="OPEN") PlanRequest(requireNotNull(doc.getString("id")),
                        YearMonth.parse(doc.getString("month"))) else null
                }.getOrNull()
            }
        onDispose { reg.remove() }
    }
    val request by rememberUpdatedState(current)
    LaunchedEffect(uid,repo,first) {
        if(first) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            combine(repo.dao.sharedRoutes(uid),repo.dao.sharedDeliveries(uid),repo.calendar,
                snapshotFlow { request }) { routes, orders, blocks, req -> ShareBatch(routes,orders,blocks,req) }
                .debounce(700).collectLatest { data ->
                    while(isActive && currentUid()==uid) {
                        try {
                            sharingStatus.value=uid to "Ожидаем подтверждение сервера…"
                            transmit(context,uid,data)
                            sharingStatus.value=uid to "Рабочие данные синхронизированы"
                            break
                        } catch(e:CancellationException) { throw e }
                        catch(_:Exception) {
                            sharingStatus.value=uid to "Не удалось синхронизировать. Повторим автоматически."
                            if(data.request!=request) break
                            delay(30000)
                            if(data.request!=request) break
                        }
                    }
                }
        }
    }
    if(showDialogs && first) {
        fun closeNotice(){prefs.edit().putBoolean(uid,true).apply();first=false}
        AlertDialog(onDismissRequest={ closeNotice() },title={Text("Синхронизация рабочих данных")},
            text={Text(NOTICE+" Передача новых записей включена автоматически. Используй приложение только для разрешённых рабочих данных.")},
            confirmButton={TextButton(onClick={closeNotice()}){Text("Закрыть")}})
    } else if(showDialogs && atHome && !first) current?.let { req ->
        AlertDialog(onDismissRequest={},title={Text("Нужен график за "+req.month)},
            text={Text("Владелец запросил блоки. Импортируй скриншот календаря за указанный месяц, проверь строки и сохрани их. После синхронизации запрос закроется.")},
            confirmButton={Button(onClick={onOpen(req)}){Text("Импортировать график")}})
    }
    return current
}
