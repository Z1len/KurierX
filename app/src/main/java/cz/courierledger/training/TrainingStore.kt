package cz.courierledger.training

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.*
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import cz.courierledger.security.KURIERX_OWNER_UID
import java.security.KeyStore
import java.util.Date
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

// Ordered across recreations so that reopening an exam waits for the last keystroke.
private val disk = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

/** Keep drafts and free text encrypted on the trainer's phone. Each blob is bound
 * to both the account and document ID. No PIN or answer text goes to Firestore. */
private class TrainingFiles(context: Context, private val uid: String) {
    private val files = context.getSharedPreferences("training_v1_$uid", Context.MODE_PRIVATE)
    private val key: SecretKey by lazy {
        val alias = "kurierx_training_v1_$uid"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun save(item: Session) {
        val json = with(item.form) {
            JSONObject().put("trainer",trainerName).put("student",studentName).put("date",date)
                .put("warehouse",warehouse).put("cycle",cycle).put("start",start).put("rounds",rounds)
                .put("createdAt",item.createdAt).put("variant",item.variant).put("answers",JSONArray(item.answers))
                .put("score",item.score).put("finishedAt",item.finishedAt).put("pending",item.pending)
        }
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE,key)
        aes.updateAAD(("$uid/"+item.id).toByteArray())
        val data = aes.iv + aes.doFinal(json.toString().toByteArray())
        check(files.edit().putString(item.id,Base64.encodeToString(data,Base64.NO_WRAP)).commit())
    }

    fun load(): List<Session?> = files.all.map { (id, value) ->
        runCatching {
            val data = Base64.decode(value as String,Base64.NO_WRAP)
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data.copyOf(12)))
            aes.updateAAD("$uid/$id".toByteArray())
            val obj = JSONObject(String(aes.doFinal(data,12,data.size-12), Charsets.UTF_8))
            val form = with(obj) {
                SessionForm(getString("trainer"),getString("student"),getString("date"),getString("warehouse"),
                    getString("cycle"),getString("start"),getString("rounds"))
            }
            val answers = obj.getJSONArray("answers")
            Session(id,form,obj.getLong("createdAt"),obj.optInt("variant").takeIf { it in 1..100 },
                List(20) { answers.getString(it) },obj.optInt("score",-1).takeIf { it in 0..20 },
                obj.optLong("finishedAt").takeIf { it > 0 },obj.getBoolean("pending"))
        }.getOrNull()
    }
}

private fun Session.remote(): Map<String,Any> = buildMap {
    put("trainerName", form.trainerName)
    put("studentName", form.studentName)
    put("date", form.date)
    put("warehouse", form.warehouse)
    put("cycle", form.cycle)
    put("start", form.start)
    put("rounds", form.rounds.toInt())
    put("createdAt", Timestamp(Date(createdAt)))
    variant?.let { put("variant",it) }
    score?.let { put("score",it) }
    finishedAt?.let { put("finishedAt",Timestamp(Date(it))) }
}

private fun decode(doc: DocumentSnapshot): Session? = runCatching {
    val form = SessionForm(doc.getString("trainerName").orEmpty(), doc.getString("studentName").orEmpty(),
        doc.getString("date").orEmpty(), doc.getString("warehouse").orEmpty(),doc.getString("cycle").orEmpty(),
        doc.getString("start").orEmpty(),doc.getLong("rounds")?.toString().orEmpty())
    require(form.error() == null)
    val variant = doc.getLong("variant")?.toInt()?.also { require(it in 1..100) }
    val score = doc.getLong("score")?.toInt()?.also { require(variant != null && it in 0..20) }
    Session(doc.id,form,requireNotNull(doc.getTimestamp("createdAt")).toDate().time,variant,
        score = score, finishedAt = doc.getTimestamp("finishedAt")?.toDate()?.time, pending = false)
}.getOrNull()

internal class TrainingStore(context: Context, private val uid: String) {
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()
    private val records = db.collection("training").document(uid).collection("records")
    private val config = db.collection("trainingConfig").document("main")
    private val files = TrainingFiles(context.applicationContext,uid)
    private val inFlight = mutableSetOf<String>()
    private var attached = true
    fun detach() { attached = false }
    private fun signedIn() = attached && auth.currentUser?.uid == uid
    var loading by mutableStateOf(true)
        private set
    var localError by mutableStateOf(false)
        private set
    var networkError by mutableStateOf(false)
        private set
    var configError by mutableStateOf(false)
        private set
    var links by mutableStateOf(LearningLinks())
        private set
    val entries = mutableStateMapOf<String,Session>()

    suspend fun open() {
        val stored = withContext(disk) { runCatching { files.load() }.getOrNull() }
        localError = stored == null || stored.any { it == null }
        stored?.filterNotNull()?.forEach { entries[it.id] = it }
        loading = false
        refresh()
    }

    fun refresh() {
        if (!signedIn()) { networkError = true; configError = true; return }
        entries.values.toList().filter { it.pending }.forEach { sync(it) }
        records.get(Source.SERVER).addOnSuccessListener { result ->
            if (!signedIn()) return@addOnSuccessListener
            networkError = false
            result.documents.mapNotNull(::decode).forEach { remote ->
                val local = entries[remote.id]
                if (local == null || remote.stage > local.stage) {
                    entries[remote.id] = remote
                    persist(remote)
                }
            }
        }.addOnFailureListener { networkError = true }
        config.get().addOnSuccessListener { snap ->
            if (!signedIn()) return@addOnSuccessListener
            val result = LearningLinks(snap.getString("formUrl").orEmpty(),
                snap.getString("guideUrl").orEmpty(),snap.getString("notes").orEmpty())
            configError = !result.valid()
            if (result.valid()) links = result
        }.addOnFailureListener { configError = true }
    }

    fun setLinks(value: LearningLinks, onResult: (Boolean) -> Unit) {
        if (uid != KURIERX_OWNER_UID || !signedIn() || !value.valid()) {
            onResult(false)
            return
        }
        config.set(mapOf("formUrl" to value.formUrl,"guideUrl" to value.guideUrl,"notes" to value.notes))
            .addOnCompleteListener { result ->
                if (result.isSuccessful && signedIn()) { links = value; configError = false }
                onResult(result.isSuccessful)
            }
    }

    private fun persist(item: Session) {
        // A final answer must outlive the composable that submitted it.
        CoroutineScope(disk).launch {
            runCatching { files.save(item) }.onFailure {
                withContext(Dispatchers.Main) { localError = true }
            }
        }
    }

    fun add(form: SessionForm): Session {
        require(form.error() == null)
        return Session(records.document().id,form.trimmed()).also { put(it) }
    }

    fun put(item: Session) {
        val old = entries[item.id]
        if (old != null && (old.score != null || old.stage > item.stage)) return
        entries[item.id] = item
        persist(item)
        if (old == null || old.stage < item.stage || old.form != item.form) sync(item)
    }

    private fun sync(item: Session) {
        if (!item.pending || !signedIn() || !inFlight.add(item.id)) return
        val ref = records.document(item.id)
        // Transactions fail offline. Keep the encrypted copy marked for retry and
        // never replace a submitted test with a draft when reconnecting.
        db.runTransaction { transaction ->
            val snapshot = transaction.get(ref)
            val previous = if (snapshot.exists()) requireNotNull(decode(snapshot)) else null
            if (previous != null && (previous.stage > item.stage || previous.score != null ||
                    previous.variant != null && previous.variant != item.variant)) {
                previous
            } else {
                transaction.set(ref,item.remote())
                item.copy(pending = false)
            }
        }.addOnCompleteListener { task ->
            inFlight.remove(item.id)
            if (!signedIn()) return@addOnCompleteListener
            val current = entries[item.id] ?: return@addOnCompleteListener
            if (!task.isSuccessful) { networkError = true; return@addOnCompleteListener }
            val saved = task.result ?: return@addOnCompleteListener
            if (saved.stage > current.stage || saved.variant != item.variant || saved.score != item.score) {
                entries[saved.id] = saved
                persist(saved)
            } else if (current.stage == item.stage && current.form == item.form) {
                val confirmed = current.copy(pending = false)
                entries[item.id] = confirmed
                persist(confirmed)
            } else {
                sync(current)
            }
        }
    }
}
