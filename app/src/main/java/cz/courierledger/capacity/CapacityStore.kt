package cz.courierledger.capacity

import android.content.Context
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.google.firebase.firestore.*
import com.google.android.gms.tasks.Tasks
import cz.courierledger.security.RemoteProfile
import cz.courierledger.domain.CourierRepository
import cz.courierledger.addresses.currentUid
import cz.courierledger.ui.legacyOwner
import kotlinx.coroutines.*
import java.time.YearMonth
import java.util.UUID

internal class CapacityStore(val uid:String) {
    private val db=FirebaseFirestore.getInstance()
    val root get()=db.collection("capacity").document("live")
    val person get()=root.collection("people").document(uid)
    suspend fun contact(profile:RemoteProfile,phone:String,email:String,warehouse:String) = withContext(Dispatchers.IO) {
        check(currentUid()==uid)
        val number=czechPhone(phone);val mail=contactEmail(email)
        require(number!=null && mail!=null){"Проверь чешский телефон и email"}
        Tasks.await(db.runTransaction {tx->
            val old=tx.get(person)
            if(old.exists())tx.update(person,mapOf("phone" to number,"email" to mail,"updatedAt" to FieldValue.serverTimestamp()))
            else {
                val k=tx.get(db.collection("activation_keys").document(profile.activationKeyId))
                tx.set(person,mapOf("uid" to uid,"firstName" to profile.firstName,"lastName" to profile.lastName,
                    "courierId" to profile.courierId,"phone" to number,"email" to mail,"homeWarehouse" to warehouse,
                    "status" to profile.status,"threeRings" to (k.getBoolean("threeRings")==true),
                    "coordinator" to (k.getBoolean("coordinator")==true),"updatedAt" to FieldValue.serverTimestamp()))
            }
        })
    }
    suspend fun request(month:YearMonth,days:List<Map<String,Any>>,warehouse:String) = withContext(Dispatchers.IO) {
        check(uid==currentUid());require(days.isNotEmpty()&&days.size<=31)
        Tasks.await(root.collection("requests").document(UUID.randomUUID().toString()).set(mapOf("uid" to uid,
            "month" to month.toString(),"days" to encodeCapacityDays(days),"homeWarehouse" to warehouse,"status" to "PENDING",
            "phase" to if(initialPlanning(month))"INITIAL" else "CHANGE","createdAt" to FieldValue.serverTimestamp())))
    }
    suspend fun withdraw(id:String)=withContext(Dispatchers.IO){check(uid==currentUid());Tasks.await(root.collection("requests").document(id).update("status","WITHDRAWN"))}
    suspend fun respond(id:String,accepted:Boolean)=withContext(Dispatchers.IO){
        check(uid==currentUid())
        Tasks.await(db.runTransaction{tx->
            val p=root.collection("transfers").document(id);val offer=tx.get(p)
            check(offer.getString("uid")==uid && offer.getString("status")=="PENDING"){"Предложение уже изменилось"}
            if(!accepted){tx.update(p,mapOf("status" to "REJECTED","respondedAt" to FieldValue.serverTimestamp()));return@runTransaction}
            val month=requireNotNull(offer.getString("month"));val board=root.collection("months").document(month);val old=tx.get(root.collection("availability").document(month))
            val previous=old.getLong("revision") ?: 0L
            check(previous==offer.getLong("expectedRevision")){"График изменился. Попроси координатора обновить предложение."}
            val config=tx.get(root.collection("config").document("_revision"))
            check((config.getLong("revision")?:0L)==(offer.getLong("configRevision")?:0L)){"Лимиты изменились. Координатор должен пересчитать предложение."}
            val blocks=CapacityBlock.list(offer.get("after"),month).map{it.fields()}
            val revision=previous+1
            tx.update(p,mapOf("status" to "ACCEPTED","respondedAt" to FieldValue.serverTimestamp()))
            tx.update(board,FieldPath.of("assignments",uid),blocks,FieldPath.of("revision"),revision,FieldPath.of("transferId"),id,FieldPath.of("updatedAt"),FieldValue.serverTimestamp())
            tx.set(root.collection("availability").document(month),mapOf("month" to month,"revision" to revision,
                "counts" to offer.get("afterCounts"),"transferId" to id,"updatedAt" to FieldValue.serverTimestamp()))
            tx.set(person.collection("months").document(month),mapOf("month" to month,"revision" to revision,"blocks" to blocks,"updatedAt" to FieldValue.serverTimestamp()))
            tx.set(person.collection("notices").document("$revision-$month"),mapOf("type" to "SCHEDULE","month" to month,"revision" to revision,
                "title" to "Перевод на другой склад подтверждён","before" to offer.get("before"),"after" to blocks,"createdAt" to FieldValue.serverTimestamp(),"read" to false))
            val audit=mapOf("action" to "TRANSFER_ACCEPTED","displayUid" to uid,"at" to FieldValue.serverTimestamp(),"details" to mapOf("id" to id,"month" to month))
            val aid=UUID.randomUUID().toString()
            tx.set(root.collection("logs").document(aid),audit)
            tx.set(db.collection("capacityAudit").document("live").collection("entries").document(aid),audit+("actorUid" to uid))
        })
    }
}

internal fun capacityNotification(context:Context,id:String,title:String,body:String) {
    android.widget.Toast.makeText(context,title+" · "+body,android.widget.Toast.LENGTH_LONG).show()
    val manager=context.getSystemService(NotificationManager::class.java)?:return
    val channel="capacity_schedule"
    manager.createNotificationChannel(NotificationChannel(channel,"График и предложения складов",NotificationManager.IMPORTANCE_HIGH))
    val intent=Intent(context,cz.courierledger.MainActivity::class.java).putExtra("capacity",true)
    val pending=PendingIntent.getActivity(context,id.hashCode(),intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    runCatching {manager.notify(id.hashCode(),NotificationCompat.Builder(context,channel)
        .setSmallIcon(cz.courierledger.R.drawable.ic_portal_tile).setContentTitle(title).setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body)).setContentIntent(pending).setAutoCancel(true).build())}
}
