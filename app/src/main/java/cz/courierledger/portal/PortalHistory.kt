package cz.courierledger.portal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Owner-scoped, local storage of confirmed scalar readings. No frames or full OCR text. */
internal class PortalHistory(context: Context, owner: String) {
    init { require(owner.isNotBlank()) }

    private val id = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray())
        .joinToString("") { "%02x".format(it) }
    // Preserve the v1 alias and file name so the old summary remains readable after update.
    private val alias = "portal.v1.$id"
    private val file = AtomicFile(File(context.noBackupFilesDir, "$alias.bin"))
    private val preferences = context.getSharedPreferences("portal_alerts", Context.MODE_PRIVATE)

    var reminders: Boolean
        get() = preferences.getBoolean(id, false)
        set(value) { preferences.edit().putBoolean(id, value).apply() }

    // Different screens can create separate handles to the same AtomicFile.
    companion object {
        private val lock = Any()
        private val changes = MutableStateFlow(0L)
        val revision: StateFlow<Long> = changes.asStateFlow()
        private const val VERSION = 2
        private const val MAX_BYTES = 2 * 1024 * 1024
    }

    fun load(): Readings = synchronized(lock) { readArchive().display }

    fun snapshot(): PortalArchive = synchronized(lock) { readArchive() }

    fun records(): List<PortalRecord> = synchronized(lock) { readArchive().records }

    fun save(record: PortalRecord): Readings = synchronized(lock) {
        // Re-read under lock even if the UI previously loaded a valid summary. A corrupt file
        // or missing key blocks the save until the user explicitly clears the history.
        val before = readArchive()
        val after = before.append(record)
        if (after !== before) writeArchive(after)
        changes.value++
        after.display
    }

    fun clear() = synchronized(lock) {
        file.delete()
        check(absent())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        reminders = false
        changes.value++
        Unit
    }

    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create && !ks.containsAlias(alias))
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return gen.generateKey()
    }

    private fun absent(): Boolean = Files.notExists(file.baseFile.toPath()) &&
        Files.notExists(File(file.baseFile.path + ".bak").toPath())

    private fun readArchive(): PortalArchive {
        // openRead recovers interrupted writes on older versions of Android.
        val input = try {
            file.openRead()
        } catch (missing: FileNotFoundException) {
            if (absent()) return PortalArchive()
            throw missing
        }
        val bytes = input.use {
            val size = it.channel.size()
            require(size in 28L..MAX_BYTES.toLong())
            val buffer = ByteArray(size.toInt())
            DataInputStream(it).readFully(buffer)
            buffer
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, bytes, 0, 12))
        val data = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        // Legacy readings have observation times but no verified reporting period. Migrate
        // them lazily on the next save, strictly for display and never for comparison.
        if (!data.has("version")) return PortalArchive(display = decode(data))
        require(data.getInt("version") == VERSION)
        val rows = data.getJSONArray("records")
        require(rows.length() <= PortalArchive.LIMIT)
        val records = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val readings = decode(row.getJSONObject("readings"))
            require(readings.isNotEmpty())
            val record = PortalRecord(LocalDate.parse(row.getString("through")), readings, row.getBoolean("moneyConfirmed"))
            val first = row.optLong("firstCaptureAt", record.capturedAt)
            require(first in 1L..record.capturedAt)
            record.copy(firstCaptureAt = first)
        }
        return PortalArchive(decode(data.getJSONObject("display")), records)
    }

    private fun decode(data: JSONObject): Readings {
        val saved = linkedMapOf<String, PortalReview.Reading>()
        for (field in data.keys()) {
            val row = data.getJSONObject(field)
            saved[field] = PortalArchive.acceptedReading(field, row.getString("value"), row.getLong("at"))
        }
        return saved
    }

    private fun encode(values: Readings): JSONObject = JSONObject().apply {
        values.forEach { (field, row) ->
            put(field, JSONObject().put("value", row.value).put("at", row.at))
        }
    }

    private fun writeArchive(archive: PortalArchive) {
        val records = JSONArray()
        archive.records.forEach { record ->
            val row = JSONObject().put("through", record.through.toString())
                .put("moneyConfirmed", record.moneyConfirmed).put("readings", encode(record.readings))
            if (record.firstCaptureAt < record.capturedAt) row.put("firstCaptureAt", record.firstCaptureAt)
            records.put(row)
        }
        val data = JSONObject().put("version", VERSION).put("display", encode(archive.display))
            .put("records", records)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        require(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(data.toString().toByteArray(Charsets.UTF_8))
        require(bytes.size <= MAX_BYTES)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        // Some Android versions only log failures to rename the temporary file.
        check(file.readFully().contentEquals(bytes))
    }
}
