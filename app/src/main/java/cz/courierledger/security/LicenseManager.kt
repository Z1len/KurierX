package cz.courierledger.security

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

const val KURIERX_OWNER_UID = "dDUHublQoTccwtzPa1hmpyiDTd23"

data class RemoteProfile(
    val uid: String,
    val firstName: String,
    val lastName: String,
    val courierId: String,
    val deviceId: String,
    val activationKeyId: String,
    val status: String,
    val role: String,
)

sealed interface LicenseState {
    data object Loading : LicenseState
    data class NeedsActivation(val message: String? = null) : LicenseState
    data class Active(val profile: RemoteProfile) : LicenseState
    data object OwnerSignIn : LicenseState
    data object Owner : LicenseState
    data class Blocked(val status: String, val message: String) : LicenseState
    data class Error(val message: String) : LicenseState
}

data class OwnerUserRecord(
    val uid: String,
    val firstName: String,
    val lastName: String,
    val courierId: String,
    val deviceId: String,
    val activationKeyId: String,
    val status: String,
)

data class OwnerDeviceRecord(
    val deviceId: String,
    val uid: String,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val appVersion: String,
    val status: String,
)

data class OwnerKeyRecord(
    val keyId: String,
    val displayKey: String,
    val status: String,
    val userId: String?,
    val deviceId: String?,
    val trainer: Boolean = false,
)

class LicenseManager(private val context: Context) {
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()
    private val prefs = context.getSharedPreferences("kurierx_license", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<LicenseState>(LicenseState.Loading)
    val state: StateFlow<LicenseState> = _state.asStateFlow()
    private val lockPrefs = context.getSharedPreferences("kurierx_lock", Context.MODE_PRIVATE)
    private val _locked = MutableStateFlow(lockPrefs.getBoolean("locked", false) || lockPrefs.getBoolean("exam", false))
    // Persist before the trainee sees the first question. The live exam remains visible,
    // but an activity restart or an unexpected loss of the role always gates the app.
    fun startExamGuard():Boolean = PinManager(context).hasPin() &&
        lockPrefs.edit().putBoolean("exam",true).commit()

    fun finishExamGuard() {
        if(!lockPrefs.edit().remove("exam").commit()) _locked.value=true
    }

    fun closeTraining() {
        if(lockPrefs.getBoolean("exam",false)) _locked.value=true
    }

    val locked = _locked.asStateFlow()
    private val _trainer = MutableStateFlow(false)
    val trainer = _trainer.asStateFlow()
    private var keyListener: ListenerRegistration? = null

    private fun sameSession(): Boolean {
        val activeUid = when (val current = state.value) {
            is LicenseState.Active -> current.profile.uid
            LicenseState.Owner -> KURIERX_OWNER_UID
            else -> null
        }
        return SessionAccess.permitsUnlock(auth.currentUser?.uid, prefs.getString("uid", null), activeUid)
    }

    suspend fun lock() = withContext(Dispatchers.IO) {
        check(sameSession() && PinManager(context).hasPin()) { "Проверь сессию и PIN" }
        check(lockPrefs.edit().putBoolean("locked",true).commit())
        _locked.value = true
    }

    suspend fun unlock(pin: String) = withContext(Dispatchers.IO) {
        check(sameSession()) { "Сессия изменилась. Открой приложение заново." }
        val now = System.currentTimeMillis()
        check(now >= lockPrefs.getLong("next",0L)) { "Подожди 30 секунд и повтори ввод" }
        if (!PinManager(context).verify(pin)) {
            val n = lockPrefs.getInt("attempts",0)+1
            lockPrefs.edit().putInt("attempts",n).putLong("next",if(n>=5) now+30000 else 0L).commit()
            error(if(n>=5) "Повтори через 30 секунд" else "Неверный PIN")
        }
        check(sameSession()) { "Сессия изменилась. Открой приложение заново." }
        check(lockPrefs.edit().clear().commit())
        _locked.value = false
    }

    private fun watchTrainer(profile: RemoteProfile?) {
        keyListener?.remove()
        keyListener = null
        _trainer.value = false
        if (profile == null || profile.status != "ACTIVE" || profile.activationKeyId.isBlank()) return
        keyListener = db.collection("activation_keys").document(profile.activationKeyId)
            .addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { doc, _ ->
                if ((state.value as? LicenseState.Active)?.profile?.uid != profile.uid) return@addSnapshotListener
                _trainer.value = doc != null && !doc.metadata.isFromCache && !doc.metadata.hasPendingWrites() &&
                    doc.getBoolean("trainer") == true && doc.getString("status") == "USED" &&
                    doc.getString("userId") == profile.uid && doc.getString("deviceId") == profile.deviceId
            }
    }

    private var profileListener: ListenerRegistration? = null

    private var observing = false
    private val authListener = FirebaseAuth.AuthStateListener {
        if (observing) attachForCurrentUser()
    }

    // Firebase reports the persisted identity immediately, and later reports token loss.
    // Wait for explicit device registration before creating an anonymous identity.
    fun start() {
        if (observing) attachForCurrentUser()
        else {
            observing = true
            auth.addAuthStateListener(authListener)
        }
    }

    fun stop() {
        observing = false
        auth.removeAuthStateListener(authListener)
        profileListener?.remove()
        watchTrainer(null)
    }

    private fun recoveryError() = LicenseState.Error(
        "Прежняя сессия недоступна. Данные на телефоне сохранены. Проверь интернет и повтори вход. " +
            "Если это не поможет, сообщи владельцу код устройства ${currentDeviceCode()}. Не удаляй приложение."
    )

    private fun cachedStateOrError(error: String): LicenseState {
        val uid = auth.currentUser?.uid
        val status = prefs.getString("status", null)
        if (uid != null && uid == prefs.getString("uid", null) && status == "ACTIVE" &&
            prefs.getString("deviceId", null) == deviceId()) {
            return LicenseState.Active(
                RemoteProfile(
                    uid = uid,
                    firstName = prefs.getString("firstName", "").orEmpty(),
                    lastName = prefs.getString("lastName", "").orEmpty(),
                    courierId = prefs.getString("courierId", "").orEmpty(),
                    deviceId = prefs.getString("deviceId", deviceId()).orEmpty(),
                    activationKeyId = prefs.getString("activationKeyId", "").orEmpty(),
                    status = status,
                    role = "USER"
                )
            )
        }
        return LicenseState.Error(error)
    }

    private fun attachForCurrentUser() {
        profileListener?.remove()
        watchTrainer(null)
        val current = auth.currentUser
        val route = SessionAccess.resolve(current?.uid, prefs.getString("uid",null), current?.isAnonymous == true)
        if (route != SessionAccess.CHECK_PROFILE) {
            _state.value = when (route) {
                SessionAccess.OWNER -> {
                    prefs.edit().putString("uid",KURIERX_OWNER_UID).apply()
                    LicenseState.Owner
                }
                SessionAccess.OWNER_LOGIN -> LicenseState.OwnerSignIn
                SessionAccess.REGISTER -> LicenseState.NeedsActivation()
                else -> recoveryError()
            }
            return
        }

        val user = requireNotNull(current)
        val ref = db.collection("users").document(user.uid)
        profileListener = ref.addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { snap, err ->
            if (!observing || auth.currentUser?.uid != user.uid ||
                snap?.metadata?.hasPendingWrites() == true) return@addSnapshotListener
            if (err != null) {
                watchTrainer(null)
                _state.value = cachedStateOrError("Не удалось проверить лицензию: ${err.message}")
                return@addSnapshotListener
            }
            if (snap == null || !snap.exists()) {
                watchTrainer(null)
                if (prefs.getString("uid",null)==user.uid && prefs.contains("activationKeyId")) {
                    if (snap?.metadata?.isFromCache == true) {
                        _state.value=cachedStateOrError("Подключись к интернету для проверки лицензии")
                        return@addSnapshotListener
                    }
                    // Do not rebind the same anonymous identity (and its records) after revocation.
                    prefs.edit().putString("status","REVOKED").apply()
                    _state.value=LicenseState.Blocked("REVOKED","Профиль удалён владельцем. Свяжись с ним для восстановления доступа.")
                    return@addSnapshotListener
                }
                // An empty local cache is not proof that the old UID has no registration.
                _state.value = if (snap?.metadata?.isFromCache == true && state.value !is LicenseState.NeedsActivation)
                    LicenseState.Error("Подключись к интернету для проверки регистрации устройства.")
                else LicenseState.NeedsActivation()
                return@addSnapshotListener
            }
            val profile = RemoteProfile(
                uid = user.uid,
                firstName = snap.getString("firstName").orEmpty(),
                lastName = snap.getString("lastName").orEmpty(),
                courierId = snap.getString("courierId").orEmpty(),
                deviceId = snap.getString("deviceId").orEmpty(),
                activationKeyId = snap.getString("activationKeyId").orEmpty(),
                status = snap.getString("status") ?: "REVOKED",
                role = snap.getString("role") ?: "USER",
            )
            if (profile.deviceId != deviceId() || profile.activationKeyId.isBlank()) {
                watchTrainer(null)
                _state.value = recoveryError()
                return@addSnapshotListener
            }
            // Receiving the same profile from the server after a cached snapshot
            // must not briefly revoke the trainer role in the middle of an exam.
            if (profile == (state.value as? LicenseState.Active)?.profile && keyListener != null)
                return@addSnapshotListener
            cache(profile)
            watchTrainer(profile)
            _state.value = when (profile.status.uppercase(Locale.ROOT)) {
                "ACTIVE" -> LicenseState.Active(profile)
                "FROZEN" -> LicenseState.Blocked("FROZEN", "Аккаунт временно заморожен. Обратитесь к владельцу KurierX.")
                "BLACKLISTED" -> LicenseState.Blocked("BLACKLISTED", "Это устройство находится в чёрном списке KurierX.")
                else -> LicenseState.Blocked(profile.status, "Лицензия больше недействительна. Обратитесь к владельцу KurierX.")
            }
        }
    }

    suspend fun activate(firstName: String, lastName: String, courierId: String, rawKey: String, phone: String = "", email: String = "") = withContext(Dispatchers.IO) {
        require(firstName.matches(Regex("^[A-Za-z][A-Za-z '\\-]{1,39}$"))) { "Имя укажи латиницей" }
        require(lastName.matches(Regex("^[A-Za-z][A-Za-z '\\-]{1,49}$"))) { "Фамилию укажи латиницей" }
        require(courierId.matches(Regex("^[A-Za-z0-9_-]{2,30}$"))) { "Проверь ID курьера" }

        val number=cz.courierledger.capacity.czechPhone(phone)
        val mail=cz.courierledger.capacity.contactEmail(email)
        require(number!=null && mail!=null) { "Укажи чешский телефон и правильный email" }
        val key = normalizeKey(rawKey)
        require(key.startsWith("KX") && key.length == 14) { "Неверный формат ключа" }
        check(state.value is LicenseState.NeedsActivation && !prefs.contains("uid")) {
            "На этом устройстве уже есть учётная запись."
        }
        val user = auth.currentUser ?: Tasks.await(auth.signInAnonymously()).user
        check(user != null && user.isAnonymous && user.uid != KURIERX_OWNER_UID) { "Проверь сессию" }
        val uid = user.uid
        val keyId = sha256(key)
        val deviceId = deviceId()
        val userRef = db.collection("users").document(uid)
        val deviceRef = db.collection("devices").document(deviceId)
        val keyRef = db.collection("activation_keys").document(keyId)

        Tasks.await(db.runTransaction { tr ->
            val keySnap = tr.get(keyRef)
            if (!keySnap.exists()) error("Такого ключа не существует")
            if (keySnap.getString("status") != "UNUSED") error("Ключ уже использован или недействителен")
            check(keySnap.getBoolean("test")!=true && keySnap.getBoolean("coordinator")!=true) { "Этот ключ предназначен для входа через сайт планирования" }
            tr.set(db.collection("capacity").document("live").collection("people").document(uid),mapOf(
                "uid" to uid,"firstName" to firstName.trim(),"lastName" to lastName.trim(),"courierId" to courierId.trim(),
                "phone" to number,"email" to mail,"homeWarehouse" to cz.courierledger.settings.AppSettings(context).defaultWarehouse.name,
                "threeRings" to (keySnap.getBoolean("threeRings")==true),"coordinator" to false,"status" to "ACTIVE","updatedAt" to FieldValue.serverTimestamp()))

            tr.update(keyRef, mapOf(
                "status" to "USED",
                "userId" to uid,
                "deviceId" to deviceId,
                "activatedAt" to FieldValue.serverTimestamp(),
            ))
            tr.set(userRef, mapOf(
                "uid" to uid,
                "firstName" to firstName.trim(),
                "lastName" to lastName.trim(),
                "courierId" to courierId.trim(),
                "deviceId" to deviceId,
                "activationKeyId" to keyId,
                "status" to "ACTIVE",
                "role" to "USER",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ))
            tr.set(deviceRef, mapOf(
                "uid" to uid,
                "deviceId" to deviceId,
                "platform" to "ANDROID",
                "manufacturer" to Build.MANUFACTURER.orEmpty(),
                "model" to Build.MODEL.orEmpty(),
                "androidVersion" to Build.VERSION.RELEASE.orEmpty(),
                "appVersion" to appVersion(),
                "status" to "ACTIVE",
                "createdAt" to FieldValue.serverTimestamp(),
                "lastSeenAt" to FieldValue.serverTimestamp(),
            ))
            null
        })
    }

    suspend fun signInOwner(email: String, password: String) = withContext(Dispatchers.IO) {
        check(state.value == LicenseState.OwnerSignIn || state.value is LicenseState.NeedsActivation) {
            "На этом телефоне уже есть профиль."
        }
        check(prefs.getString("uid", null).let { it == null || it == KURIERX_OWNER_UID })
        val result = Tasks.await(auth.signInWithEmailAndPassword(email.trim(), password))
        if (result.user?.uid != KURIERX_OWNER_UID) {
            auth.signOut()
            error("Этот аккаунт не имеет прав владельца")
        }
    }

    // Explicit full sign-out is reserved for the password-backed owner. Keep the
    // device bound to this owner so a new courier cannot see its local database.
    suspend fun signOutOwner() = withContext(Dispatchers.IO) {
        check(state.value == LicenseState.Owner && sameSession())
        check(prefs.edit().putString("uid", KURIERX_OWNER_UID).commit())
        auth.signOut()
        _state.value = LicenseState.OwnerSignIn
    }

    fun deviceLabel(): String = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString(" ").trim()
    fun currentDeviceCode(): String = "KX-${deviceId().take(4).uppercase()}-${deviceId().drop(4).take(4).uppercase()}"

    suspend fun generateActivationKey(trainer: Boolean = false, test: Boolean = false, coordinator: Boolean = false, threeRings: Boolean = false): String = withContext(Dispatchers.IO) {
        check(auth.currentUser?.uid == KURIERX_OWNER_UID) { "Нет OWNER-доступа" }
        val bytes = ByteArray(10).also { SecureRandom().nextBytes(it) }
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val body = bytes.joinToString("") { b -> alphabet[(b.toInt() and 0xff) % alphabet.length].toString() }
        val display = "KX-${body.substring(0,4)}-${body.substring(4,8)}-${body.substring(8,10)}${randomPair(alphabet)}"
        val id = sha256(normalizeKey(display))
        val fields=mutableMapOf<String,Any>("displayKey" to display,"trainer" to trainer,"status" to "UNUSED",
            "createdBy" to KURIERX_OWNER_UID,"createdAt" to FieldValue.serverTimestamp(),"keySuffix" to display.takeLast(4),
            "test" to test,"coordinator" to coordinator,"threeRings" to threeRings,"requireContacts" to (!test&&!coordinator))
        Tasks.await(db.runTransaction {tx->
            if(test){val counter=db.collection("capacityMeta").document("testCounter");val n=(tx.get(counter).getLong("next")?:0L)+1
                fields["testIndex"]=n;fields["demoId"]="default";fields["homeWarehouse"]="LIBOC";tx.set(counter,mapOf("next" to n))}
            tx.set(db.collection("activation_keys").document(id),fields)
        })
        audit("KEY_CREATED", id, display.takeLast(4))
        display
    }

    suspend fun setTrainer(keyId: String, enabled: Boolean, expectedUid: String?) = ownerOnly {
        val key = db.collection("activation_keys").document(keyId)
        Tasks.await(db.runTransaction { tx ->
            val snapshot = tx.get(key)
            check(snapshot.exists() && snapshot.getString("userId") == expectedUid) { "Ключ изменился, открой заново" }
            if (expectedUid != null) {
                val user = db.collection("users").document(expectedUid)
                val u = tx.get(user)
                check(u.exists() && u.getString("activationKeyId") == keyId && snapshot.getString("status") == "USED")
                tx.update(user, mapOf("role" to if (enabled) "SKOLITEL" else "USER", "updatedAt" to FieldValue.serverTimestamp()))
            } else check(snapshot.getString("status") == "UNUSED")
            tx.update(key,"trainer",enabled)
            true
        })
        audit(if(enabled) "TRAINER_GRANTED" else "TRAINER_REMOVED", expectedUid ?: keyId, keyId.takeLast(4))
    }

    suspend fun deleteActivationKey(keyId: String) = ownerOnly {
        val ref = db.collection("activation_keys").document(keyId)
        val snapshot = Tasks.await(ref.get())
        check(snapshot.exists()) { "Ключ уже удалён" }
        val status = snapshot.getString("status") ?: "?"
        check(status == "UNUSED") { "Использованный ключ удаляется вместе с пользователем" }
        Tasks.await(ref.delete())
        audit("KEY_DELETED", keyId, snapshot.getString("keySuffix").orEmpty())
    }

    private fun capacityFields(batch:com.google.firebase.firestore.WriteBatch,uid:String,keyId:String?,fields:Map<String,Any>) {
        val actualKey=keyId?:Tasks.await(db.collection("users").document(uid).get()).getString("activationKeyId")?:return
        val key=Tasks.await(db.collection("activation_keys").document(actualKey).get())
        val space=if(key.getBoolean("test")==true)"demo-"+(key.getString("demoId")?:"default") else "live"
        val person=db.collection("capacity").document(space).collection("people").document(uid)
        if(Tasks.await(person.get()).exists())batch.update(person,fields+("updatedAt" to FieldValue.serverTimestamp()))
    }

    suspend fun updateUser(uid: String, firstName: String, lastName: String, courierId: String) = ownerOnly {
        val fields=mapOf<String,Any>("firstName" to firstName.trim(),"lastName" to lastName.trim(),"courierId" to courierId.trim())
        val batch=db.batch();capacityFields(batch,uid,null,fields)
        batch.update(db.collection("users").document(uid),fields+("updatedAt" to FieldValue.serverTimestamp()))
        Tasks.await(batch.commit())
        audit("USER_UPDATED", uid, "$firstName $lastName / $courierId")
    }

    suspend fun setUserStatus(user: OwnerUserRecord, status: String) = ownerOnly {
        val batch = db.batch()
        capacityFields(batch,user.uid,user.activationKeyId,mapOf("status" to status))
        batch.update(db.collection("users").document(user.uid), mapOf("status" to status, "updatedAt" to FieldValue.serverTimestamp()))
        if (user.deviceId.isNotBlank()) batch.update(db.collection("devices").document(user.deviceId), "status", status)
        Tasks.await(batch.commit())
        audit("USER_STATUS", user.uid, status)
    }

    suspend fun blacklist(user: OwnerUserRecord, reason: String) = ownerOnly {
        val batch = db.batch()
        capacityFields(batch,user.uid,user.activationKeyId,mapOf("status" to "BLACKLISTED"))
        batch.set(db.collection("blacklist").document(user.deviceId), mapOf(
            "deviceId" to user.deviceId, "uid" to user.uid, "reason" to reason, "createdAt" to FieldValue.serverTimestamp()
        ))
        batch.update(db.collection("users").document(user.uid), mapOf("status" to "BLACKLISTED", "updatedAt" to FieldValue.serverTimestamp()))
        batch.update(db.collection("devices").document(user.deviceId), "status", "BLACKLISTED")
        Tasks.await(batch.commit())
        audit("BLACKLIST", user.uid, reason)
    }

    suspend fun removeFromBlacklist(user: OwnerUserRecord) = ownerOnly {
        val batch = db.batch()
        capacityFields(batch,user.uid,user.activationKeyId,mapOf("status" to "ACTIVE"))
        batch.delete(db.collection("blacklist").document(user.deviceId))
        batch.update(db.collection("users").document(user.uid), mapOf("status" to "ACTIVE", "updatedAt" to FieldValue.serverTimestamp()))
        batch.update(db.collection("devices").document(user.deviceId), "status", "ACTIVE")
        Tasks.await(batch.commit())
        audit("BLACKLIST_REMOVED", user.uid, "")
    }

    suspend fun deleteUser(user: OwnerUserRecord) = ownerOnly {
        val batch = db.batch()
        capacityFields(batch,user.uid,user.activationKeyId,mapOf("status" to "DELETED"))
        batch.delete(db.collection("users").document(user.uid))
        if (user.deviceId.isNotBlank()) batch.delete(db.collection("devices").document(user.deviceId))
        if (user.activationKeyId.isNotBlank()) batch.delete(db.collection("activation_keys").document(user.activationKeyId))
        Tasks.await(batch.commit())
        audit("USER_DELETED", user.uid, user.deviceId)
    }

    private suspend fun ownerOnly(block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        check(auth.currentUser?.uid == KURIERX_OWNER_UID) { "Нет OWNER-доступа" }
        block()
    }

    private fun audit(action: String, target: String, detail: String) {
        db.collection("audit_log").add(mapOf(
            "actor" to KURIERX_OWNER_UID,
            "action" to action,
            "target" to target,
            "detail" to detail,
            "createdAt" to FieldValue.serverTimestamp(),
        ))
    }

    private fun cache(p: RemoteProfile) {
        prefs.edit()
            .putString("uid", p.uid).putString("firstName", p.firstName).putString("lastName", p.lastName)
            .putString("courierId", p.courierId).putString("deviceId", p.deviceId)
            .putString("activationKeyId", p.activationKeyId).putString("status", p.status).apply()
    }

    private fun deviceId(): String {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        return sha256("$androidId|${context.packageName}|${Build.MANUFACTURER}|${Build.MODEL}")
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun normalizeKey(v: String): String = v.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]"), "")
    private fun sha256(v: String): String = MessageDigest.getInstance("SHA-256").digest(v.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun randomPair(alphabet: String): String = buildString { repeat(2) { append(alphabet[SecureRandom().nextInt(alphabet.length)]) } }
}

