package cz.courierledger.addresses

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class Reports(
    val others: Set<Flag> = emptySet(),
    val mine: Set<Flag> = emptySet(),
    val unavailable: Boolean = false,
    val checkedAt: Long = android.os.SystemClock.elapsedRealtime()
)

internal fun currentUid(): String? = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()

/** One profile per signed-in courier. Private fields never enter a Firestore document. */
internal class AddressStore private constructor(context: Context, private val uid: String?) {
    private val scopeId = AddressHints.account(uid)
    private val prefs = context.getSharedPreferences("private_flags_$scopeId", Context.MODE_PRIVATE)
    val version = MutableStateFlow(0)
    val online = uid != null
    val enabled = MutableStateFlow(online && prefs.getBoolean("readShared", false))
    val reports = MutableStateFlow<Map<String, Reports>>(emptyMap())
    private val lock = Mutex()
    private val reading = Mutex()

    companion object {
        private var current: AddressStore? = null

        @Synchronized
        fun get(context: Context, uid: String?): AddressStore =
            current?.takeIf { it.uid == uid }
                ?: AddressStore(context.applicationContext, uid).also { current = it }
    }

    private val key: SecretKey by lazy {
        val alias = "kx_notes_v1_$scopeId"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun read(id: String): Mark? {
        val saved = prefs.getString("p_$id", null) ?: return null
        val blob = Base64.decode(saved, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        c.updateAAD(id.toByteArray())
        val data = JSONObject(String(c.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8))
        val flags = data.getJSONArray("flags")
        return Mark(data.getString("address"), AddressHints.decode(List(flags.length()) { flags.getString(it) }),
            data.getString("note"))
    }

    suspend fun one(id: String) = withContext(Dispatchers.IO) { read(id) }

    suspend fun list() = withContext(Dispatchers.IO) {
        prefs.all.keys.filter { it.startsWith("p_") }.mapNotNull { read(it.removePrefix("p_")) }
            .sortedBy { it.address }
    }

    suspend fun save(mark: Mark) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(uid == currentUid())
            val id = AddressHints.id(mark.address)
            val edit = prefs.edit()
            if (mark.empty) edit.remove("p_$id")
            else {
                val json = JSONObject().put("address", mark.address).put("note", mark.note)
                    .put("flags", JSONArray(mark.tags.map { it.name }))
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, key)
                c.updateAAD(id.toByteArray())
                val bytes = c.iv + c.doFinal(json.toString().toByteArray())
                edit.putString("p_$id", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
            check(edit.commit())
            version.update { it + 1 }
        }
    }

    fun allowReads(allow: Boolean) {
        prefs.edit().putBoolean("readShared", allow).apply()
        enabled.value = online && allow
        if (!enabled.value) reports.value = emptyMap()
    }

    private fun collection(id: String) = FirebaseFirestore.getInstance().collection("address_hints")
        .document(id).collection("reports")

    // A one-shot server read avoids stale local Firestore results after revocation.
    suspend fun refresh(id: String, force: Boolean = false) = withContext(Dispatchers.IO) {
        reading.withLock {
            if (!online || !enabled.value || currentUid() != uid) return@withLock
            val previous = reports.value[id]
            if (!force && previous != null && android.os.SystemClock.elapsedRealtime() - previous.checkedAt <
                (if (previous.unavailable) 30_000L else 180_000L)) return@withLock
            val latest = try {
                val docs = Tasks.await(collection(id).orderBy("updatedAt",
                    com.google.firebase.firestore.Query.Direction.DESCENDING).limit(80).get(Source.SERVER),
                    8, TimeUnit.SECONDS).documents
                val others = mutableSetOf<Flag>()
                val mine = mutableSetOf<Flag>()
                for (doc in docs) {
                    val tags = AddressHints.decode(doc.get("tags") as? List<*> ?: continue)
                    if (doc.id == uid) mine.addAll(tags) else others.addAll(tags)
                }
                Reports(others, mine)
            } catch (_: Exception) { Reports(unavailable = true) }
            if (enabled.value && currentUid() == uid) reports.update { it + (id to latest) }
        }
    }

    // Write only the signed-in user's enum values. Transactions fail offline instead of
    // silently queuing a publication that the user might assume was cancelled.
    suspend fun publish(id: String, tags: Set<Flag>) = withContext(Dispatchers.IO) {
        val author = requireNotNull(uid)
        check(currentUid() == author)
        val db = FirebaseFirestore.getInstance()
        val ref = collection(id).document(author)
        Tasks.await(db.runTransaction { tx ->
            tx.get(ref)
            if (tags.isEmpty()) tx.delete(ref)
            else tx.set(ref, mapOf("tags" to tags.map { it.name }, "updatedAt" to FieldValue.serverTimestamp()))
            true
        }, 12, TimeUnit.SECONDS)
        if (enabled.value) refresh(id, true)
    }
}
