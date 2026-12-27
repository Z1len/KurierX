package cz.courierledger.capacity

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FieldValue
import cz.courierledger.addresses.currentUid
import java.security.MessageDigest

internal object CapacityNavigation {
    val requested=kotlinx.coroutines.flow.MutableStateFlow(false)
    fun route(intent:android.content.Intent?) {if(intent?.getBooleanExtra("capacity",false)==true)requested.value=true}
}

internal fun savePushToken(uid:String,token:String) {
    if(currentUid()!=uid||token.isBlank())return
    val id=MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString(""){"%02x".format(it)}
    FirebaseFirestore.getInstance().collection("capacity").document("live").collection("people").document(uid)
        .collection("pushTokens").document(id).set(mapOf("token" to token,"updatedAt" to FieldValue.serverTimestamp()))
}
class CapacityMessaging:FirebaseMessagingService(){
    override fun onNewToken(token:String){currentUid()?.let{savePushToken(it,token)}}
    override fun onMessageReceived(message:RemoteMessage){
        val data=message.data
        if(data["uid"]!=currentUid())return
        capacityNotification(applicationContext,data["id"]?:message.messageId?:"capacity",data["title"]?:"График изменён",data["body"]?:"Открой календарь KurierX")
    }
}
