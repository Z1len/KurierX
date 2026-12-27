package cz.courierledger.addresses

import android.content.Context
import cz.courierledger.fuel.Geo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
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
    val confirmations: Map<Flag, Int> = emptyMap(),
    val updatedAt: Long? = null,
    val mine: Set<Flag> = emptySet(),
    val unavailable: Boolean = false,
    val pins: List<AddressPin> = emptyList(),
    val pinsUnavailable: Boolean = false,
    val published: Boolean = false,
    val checkedAt: Long = android.os.SystemClock.elapsedRealtime()
)

internal fun currentUid(): String? = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()

/** One profile per signed-in courier. Private fields never enter a Firestore document. */
internal class AddressStore private constructor(context: Context, private val uid: String?) {
    private val scopeId = AddressHints.account(uid)
    private val prefs = context.getSharedPreferences("private_flags_$scopeId", Context.MODE_PRIVATE)
    val buildings = BuildingLookup()
    val version = MutableStateFlow(0)
    val online = uid != null
    val enabled = MutableStateFlow(online && prefs.getBoolean("readShared", true))
    val reports = MutableStateFlow<Map<String, Reports>>(emptyMap())
    private val lock = Mutex()
    private val reading = Semaphore(4)
    val mapsAllowed = MutableStateFlow(prefs.getBoolean("routeMaps", true))

    fun allowMaps(allow: Boolean) {
        prefs.edit().putBoolean("routeMaps", allow).apply()
        mapsAllowed.value = allow
    }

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
        fun flags(name: String): Set<Flag> {
            val a = data.optJSONArray(name) ?: return emptySet()
            return AddressHints.decode(List(a.length()) { a.getString(it) })
        }
        val coords = data.optJSONArray("pins") ?: JSONArray()
        val pins = List(coords.length()) { index ->
            val t = coords.getJSONObject(index)
            AddressPin(PinKind.valueOf(t.getString("kind")), Geo(t.getDouble("lat"), t.getDouble("lon")),
                shared = t.getBoolean("shared"), id = t.getString("id"))
        }
        return Mark(data.getString("address"), flags("flags"), data.getString("note"), pins, flags("published"))
    }

    suspend fun one(id: String) = withContext(Dispatchers.IO) { read(id) }

    suspend fun list() = withContext(Dispatchers.IO) {
        prefs.all.keys.filter { it.startsWith("p_") }.mapNotNull { read(it.removePrefix("p_")) }
            .sortedBy { it.address }
    }

    // Serialize the entire publication, including its local copy, with corrections to this profile.
    private suspend fun mutate(action: () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(uid == currentUid())
            action()
        }
    }

    suspend fun change(address: String, editMark: (Mark) -> Mark) = mutate {
        changeLocal(address, editMark)
    }

    private fun changeLocal(address: String, editMark: (Mark) -> Mark) {
        val id = AddressHints.id(address)
        store(id, editMark(read(id) ?: Mark(address)))
    }

    // A changed lift mark must not silently rewrite the courier's earlier months.
    // The undated legacy value is reliable only from the first day this version runs.
    private val firstObserved = prefs.getString("tagHistoryStart", null)
        ?: java.time.LocalDate.now().toString().also { prefs.edit().putString("tagHistoryStart", it).apply() }
    private val histories = java.util.concurrent.ConcurrentHashMap<String, Map<String, Set<Flag>>>()

    private fun ownTags(mark: Mark): Set<Flag> =
        AddressHints.mergeTags(mark.tags, mark.published, emptySet(), null)

    private fun history(id: String): Map<String, Set<Flag>> {
        val encoded = prefs.getString("h_$id", null)
            ?: return read(id)?.let { mapOf(firstObserved to ownTags(it)) }.orEmpty()
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        c.updateAAD("history|$id".toByteArray())
        val obj = JSONObject(String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8))
        return obj.keys().asSequence().associateWith { date ->
            val tags = obj.getJSONArray(date)
            AddressHints.decode(List(tags.length()) { tags.getString(it) })
        }
    }

    suspend fun tagHistory(id: String, date: String): Set<Flag> {
        if (!prefs.contains("h_$id") && !prefs.contains("p_$id")) return emptySet()
        val all = histories[id] ?: withContext(Dispatchers.IO) {
            lock.withLock {
                histories[id] ?: history(id).also { histories[id] = it }
            }
        }
        return all.filterKeys { it <= date }.maxByOrNull { it.key }?.value.orEmpty()
    }

    private fun store(id: String, mark: Mark, removeId: String? = null) {
        check(uid == currentUid())
        val edit = prefs.edit()
        val timeline = history(id).toMutableMap()
        if (removeId != null && removeId != id) {
            for ((day, tags) in history(removeId)) timeline.putIfAbsent(day, tags)
            edit.remove("h_$removeId")
        }
        val today = java.time.LocalDate.now().toString()
        val known = ownTags(mark)
        if (known != timeline.filterKeys { it <= today }.maxByOrNull { it.key }?.value.orEmpty()) {
            timeline[today] = known
        }
        if (timeline.isNotEmpty()) {
            val obj = JSONObject()
            for ((day, tags) in timeline) obj.put(day, JSONArray(tags.map { it.name }))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD("history|$id".toByteArray())
            val blob = cipher.iv + cipher.doFinal(obj.toString().toByteArray())
            edit.putString("h_$id", Base64.encodeToString(blob, Base64.NO_WRAP))
        }
        if (mark.empty) edit.remove("p_$id")
        else {
            val json = JSONObject().put("address", mark.address).put("note", mark.note)
                .put("flags", JSONArray(mark.tags.map { it.name }))
                .put("published", JSONArray(mark.published.map { it.name }))
                .put("pins", JSONArray(mark.pins.map { pin ->
                    JSONObject().put("kind", pin.kind.name).put("id", pin.id).put("shared", pin.shared)
                        .put("lat", pin.point.lat).put("lon", pin.point.lon)
                }))
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key)
            c.updateAAD(id.toByteArray())
            val bytes = c.iv + c.doFinal(json.toString().toByteArray())
            edit.putString("p_$id", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        // The key is authenticated by AES-GCM, so re-encrypt before removing the old key in one edit.
        if (removeId != null && removeId != id) edit.remove("p_$removeId")
        check(edit.commit())
        histories.remove(id)
        if (removeId != null) histories.remove(removeId)
        version.update { it + 1 }
    }

    suspend fun correctAddress(oldAddress: String, newAddress: String) = mutate {
        val address = newAddress.trim()
        require(AddressHints.canonical(address).isNotBlank())
        val source = AddressHints.id(oldAddress)
        val target = AddressHints.id(address)
        val old = read(source) ?: Mark(oldAddress)
        if (source == target) {
            if (!old.empty && old.address != address) store(target, old.copy(address = address))
            return@mutate
        }
        val report = reports.value[source]
        val pins = AddressCorrection.sharedPinIds(old, report?.pins.orEmpty())
        val shared = pins.isNotEmpty() || old.published.isNotEmpty() || report?.published == true
        if (old.empty && !shared) return@mutate
        val current = read(target) ?: Mark(address)
        // A private correction works offline. For shared items an unsuccessful transaction leaves
        // both local entries untouched. A retry reads the destination if the server already moved it.
        val moved = if (shared) movePublished(source, target, pins) else null
        store(target, AddressCorrection.merge(address, current, old, moved), removeId = source)
        if (moved != null && enabled.value) reports.update { all ->
            fun patched(key: String, labels: List<String>, added: List<AddressPin>): Reports {
                val previous = all[key] ?: Reports()
                return previous.copy(mine = AddressHints.decode(labels), published = labels.isNotEmpty(),
                    pins = previous.pins.filterNot { it.mine && it.id in pins } + added,
                    checkedAt = -180_000L)
            }
            all + (source to patched(source, emptyList(), emptyList())) +
                (target to patched(target, moved.flags, moved.pins))
        }
    }

    fun allowReads(allow: Boolean) {
        prefs.edit().putBoolean("readShared", allow).apply()
        enabled.value = online && allow
        if (!enabled.value) reports.value = emptyMap()
    }

    private fun collection(id: String) = FirebaseFirestore.getInstance().collection("address_hints")
        .document(id).collection("reports")

    private fun points(id: String) = FirebaseFirestore.getInstance().collection("address_hints")
        .document(id).collection("points")

    // Only read and move this author's already-public values. Deleted server rows stay deleted
    // even if the device has an old cached copy. No raw address, local flags or notes enter Firestore.
    private fun movePublished(source: String, target: String, ids: Set<String>): MovedPublication {
        val author = requireNotNull(uid)
        val db = FirebaseFirestore.getInstance()
        fun DocumentSnapshot.labels(): List<String> = if (!exists()) emptyList()
            else (get("tags") as List<*>).map { it as String }
        fun DocumentSnapshot.ownPoint(): AddressPin? {
            if (!exists()) return null
            check(getString("author") == author)
            return AddressPin(PinKind.valueOf(checkNotNull(getString("kind"))),
                Geo(checkNotNull(getDouble("lat")), checkNotNull(getDouble("lon"))),
                shared = true, id = id)
        }
        return Tasks.await(db.runTransaction { tx ->
            check(currentUid() == author)
            val original = tx.get(collection(source).document(author)).labels()
            val existing = tx.get(collection(target).document(author)).labels()
            val merged = AddressCorrection.publishedFlags(existing, original)
            // Firestore requires all reads to precede every write.
            val pairs = ids.map { id ->
                val old = tx.get(points(source).document(id)).ownPoint()
                val present = tx.get(points(target).document(id)).ownPoint()
                check(old == null || present == null || old == present)
                old to present
            }
            check(currentUid() == author)
            fun event(hash: String, action: String, flags: List<String>) {
                tx.set(db.collection("addressEvents").document(), mapOf("author" to author,
                    "hash" to hash, "action" to action, "flags" to flags,
                    "createdAt" to FieldValue.serverTimestamp()))
            }
            if (merged != existing) {
                tx.set(collection(target).document(author),
                    mapOf("tags" to merged, "updatedAt" to FieldValue.serverTimestamp()))
                event(target, "PUBLISH", merged)
            }
            if (original.isNotEmpty()) {
                tx.delete(collection(source).document(author))
                event(source, "REMOVE", emptyList())
            }
            for ((pin, present) in pairs) {
                if (pin == null) continue
                val kind = pin.kind.name
                if (present == null) {
                    tx.set(points(target).document(pin.id), mapOf("kind" to kind,
                        "lat" to pin.point.lat, "lon" to pin.point.lon, "author" to author,
                        "updatedAt" to FieldValue.serverTimestamp()))
                    event(target, "POINT", listOf(kind))
                }
                tx.delete(points(source).document(pin.id))
                event(source, "POINT_REMOVE", listOf(kind))
            }
            MovedPublication(merged, pairs.mapNotNull { (old, present) -> present ?: old })
        }, 20, TimeUnit.SECONDS)
    }

    // Release our slot immediately on screen change, even if Firestore is offline.
    // The SDK can still finish the request, but the cancelled caller cannot publish it.
    private suspend fun serverRows(query: Query): QuerySnapshot? =
        withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<QuerySnapshot?> { cont ->
                query.orderBy("updatedAt", Query.Direction.DESCENDING).limit(80).get(Source.SERVER)
                    .addOnCompleteListener { result ->
                        if (cont.isActive) cont.resume(if (result.isSuccessful) result.result else null)
                    }
            }
        }

    // A one-shot server read avoids stale local Firestore results after revocation.
    suspend fun refresh(id: String, force: Boolean = false) = withContext(Dispatchers.IO) {
        reading.withPermit {
            if (!online || !enabled.value || currentUid() != uid) return@withPermit
            val previous = reports.value[id]
            if (!force && previous != null && android.os.SystemClock.elapsedRealtime() - previous.checkedAt <
                (if (previous.unavailable) 30_000L else 180_000L)) return@withPermit
            coroutineScope {
                val coordinates = async {
                    try { serverRows(points(id))?.documents }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                }
                val latest = try {
                    val docs = checkNotNull(serverRows(collection(id))).documents
                    val others = mutableSetOf<Flag>()
                    val mine = mutableSetOf<Flag>()
                    val counts = mutableMapOf<Flag, Int>()
                    for (doc in docs) {
                        val tags = AddressHints.decode(doc.get("tags") as? List<*> ?: continue)
                        if (doc.id == uid) mine.addAll(tags) else {
                            others.addAll(tags)
                            tags.forEach { counts[it] = (counts[it] ?: 0) + 1 }
                        }
                    }
                    Reports(others = others, mine = mine, published = docs.any { it.id == uid },
                        confirmations = counts, updatedAt = docs.firstOrNull { it.id != uid }
                            ?.getTimestamp("updatedAt")?.toDate()?.time)
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { Reports(unavailable = true) }
                val skipPins = !enabled.value || currentUid() != uid || latest.unavailable
                if (skipPins) coordinates.cancel()
                val result = if (skipPins) latest.copy(pinsUnavailable = true) else try {
                    val docs = checkNotNull(coordinates.await())
                    latest.copy(pins = docs.mapNotNull { doc ->
                        val lat = doc.getDouble("lat") ?: return@mapNotNull null
                        val lon = doc.getDouble("lon") ?: return@mapNotNull null
                        val kind = PinKind.entries.find { it.name == doc.getString("kind") } ?: return@mapNotNull null
                        AddressPin(kind, Geo(lat, lon), doc.getString("author") == uid, true, doc.id)
                    })
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { latest.copy(pinsUnavailable = true) }
                if (enabled.value && currentUid() == uid) reports.update { all ->
                    // Keep a newer local publication if the network reply was already in flight.
                    if (all[id] === previous) all + (id to result) else all
                }
            }
        }
    }

    // Write only the signed-in user's enum values. Transactions fail offline instead of
    // silently queuing a publication that the user might assume was cancelled.
    suspend fun publish(address: String, tags: Set<Flag>) = mutate {
        val id = AddressHints.id(address)
        val author = requireNotNull(uid)
        check(currentUid() == author)
        val db = FirebaseFirestore.getInstance()
        val ref = collection(id).document(author)
        Tasks.await(db.runTransaction { tx ->
            tx.get(ref)
            tx.set(db.collection("addressEvents").document(),mapOf(
                "author" to author,"hash" to id,"flags" to tags.map { it.name },
                "action" to if(tags.isEmpty()) "REMOVE" else "PUBLISH","createdAt" to FieldValue.serverTimestamp()))
            if (tags.isEmpty()) tx.delete(ref)
            else tx.set(ref, mapOf("tags" to tags.map { it.name }, "updatedAt" to FieldValue.serverTimestamp()))
            true
        }, 12, TimeUnit.SECONDS)
        changeLocal(address) { it.copy(published = tags) }
        if (enabled.value) reports.update { all ->
            all + (id to (all[id] ?: Reports()).copy(mine = tags, published = tags.isNotEmpty()))
        }
    }

    suspend fun updatePin(address: String, pin: AddressPin, remove: Boolean) = mutate {
        check(pin.mine)
        val id = AddressHints.id(address)
        if (pin.shared) {
            val author = requireNotNull(uid)
            check(currentUid() == author)
            val ref = points(id).document(pin.id)
            Tasks.await(FirebaseFirestore.getInstance().runTransaction { tx ->
                val prior = tx.get(ref)
                check(!prior.exists() || prior.getString("author") == author)
                tx.set(FirebaseFirestore.getInstance().collection("addressEvents").document(),mapOf(
                    "author" to author,"hash" to id,"flags" to listOf(pin.kind.name),
                    "action" to if(remove) "POINT_REMOVE" else "POINT","createdAt" to FieldValue.serverTimestamp()))
                if (remove) {
                    if (prior.exists()) tx.delete(ref)
                } else tx.set(ref, mapOf("kind" to pin.kind.name, "lat" to pin.point.lat,
                    "lon" to pin.point.lon, "author" to author, "updatedAt" to FieldValue.serverTimestamp()))
                true
            }, 12, TimeUnit.SECONDS)
        }
        fun updated(list: List<AddressPin>) = list.filterNot { it.id == pin.id } +
            if (remove) emptyList() else listOf(pin)
        changeLocal(address) { it.copy(pins = updated(it.pins)) }
        if (pin.shared && enabled.value) reports.update { all ->
            val previous = all[id] ?: Reports()
            all + (id to previous.copy(pins = updated(previous.pins)))
        }
    }
}
