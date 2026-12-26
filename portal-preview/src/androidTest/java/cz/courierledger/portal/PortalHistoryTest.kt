package cz.courierledger.portal

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher

/** Exercises actual AndroidKeyStore and AtomicFile APIs, using isolated synthetic owners. */
@RunWith(AndroidJUnit4::class)
class PortalHistoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val owner = UUID.randomUUID().toString()
    private val id = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val alias = "portal.v1.$id"
    private val file = File(context.noBackupFilesDir, "$alias.bin")
    private val day = LocalDate.of(2026, 12, 31)
    private val history = PortalHistory(context, owner)
    private fun orders(at: Long) = PortalRecord(day,
        mapOf("orders_month" to PortalReview.Reading(at.toString(), at, false)), false)

    @org.junit.After fun cleanup() = history.clear()

    @Test fun migrationOwnerIsolationAndExplicitDeletion() {
        history.save(orders(1))
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val legacy = """{"tips":{"value":"420 Kč","at":1}}"""
        file.writeBytes(cipher.iv + cipher.doFinal(legacy.toByteArray()))
        assertEquals("420 Kč", history.load()["tips"]?.value)
        assertTrue(history.records().isEmpty())
        val revision = PortalHistory.revision.value
        history.save(orders(2))
        assertTrue(PortalHistory.revision.value > revision)
        val reopened = PortalHistory(context, owner)
        assertEquals("420 Kč", reopened.load()["tips"]?.value)
        assertEquals(setOf("orders_month"), reopened.records().single().readings.keys)
        assertTrue(PortalHistory(context, owner + "-other").load().isEmpty())
        history.reminders = true
        history.clear()
        assertFalse(reopened.reminders)
        assertTrue(reopened.records().isEmpty())
        assertFalse(file.exists())
    }

    @Test fun repeatedCaptureKeepsBothTimesAfterReopeningHistory() {
        fun scan(at: Long) = PortalRecord(day,
            mapOf("orders_month" to PortalReview.Reading("117", at, false)), false)
        history.save(scan(5))
        history.save(scan(11))
        val saved = PortalHistory(context, owner).records().single()
        assertEquals(5L, saved.firstCaptureAt)
        assertEquals(11L, saved.capturedAt)
    }

    @Test fun unreadableFileIsNeverOverwrittenByAnotherSave() {
        history.save(orders(1))
        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        assertTrue(runCatching { history.save(orders(2)) }.isFailure)
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun concurrentHandlesDoNotLoseUpdates() {
        val executor = Executors.newFixedThreadPool(3)
        try {
            val tasks = (1L..8L).map { at ->
                executor.submit { PortalHistory(context, owner).save(orders(at)) }
            }
            tasks.forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
        assertEquals((8L downTo 1L).toList(), history.records().map { it.capturedAt })
    }
}
