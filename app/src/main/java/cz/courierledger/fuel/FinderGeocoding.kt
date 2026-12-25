package cz.courierledger.fuel

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** One request per address, shared by the map, warehouse and FuelFinder. Cancelling one
 * screen must not abort a lookup still needed by another. Only successes are cached. */
internal class FinderGeocoding(
    private val timeoutMs: Long = 7_000L,
    private val maxPending: Int = 16
) {
    private val cache = FinderCache<String, Geo>(256, 30 * 60_000L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workers = Semaphore(6)
    private class Ticket(val task: Deferred<Geo>, var users: Int = 1)
    private val pending = mutableMapOf<String, Ticket>()

    fun cached(query: String): Geo? = cache[query.trim()]

    suspend fun resolve(query: String, request: suspend (String) -> Geo?): Geo {
        currentCoroutineContext().ensureActive()
        val key = query.trim()
        val ticket = synchronized(pending) {
            cache[key]?.let { return it }
            pending[key]?.also { it.users++ } ?: run {
                check(pending.size < maxPending) { "Геокодер занят. Повтори поиск." }
                val job = scope.async(start = CoroutineStart.LAZY) {
                    val point = withTimeoutOrNull(timeoutMs) {
                        workers.withPermit { request(key) }
                    } ?: error("Не удалось определить адрес. Уточни город или введи координаты.")
                    currentCoroutineContext().ensureActive()
                    cache[key] = point
                    point
                }
                Ticket(job).also { pending[key] = it }
            }
        }
        try {
            return ticket.task.await()
        } finally {
            synchronized(pending) {
                if (--ticket.users == 0) {
                    pending.remove(key)
                    ticket.task.cancel()
                }
            }
        }
    }
}

internal object SystemCoordinates {
    // Older Android implementations can keep a Binder request blocked even after
    // interrupt(). Bound both active and queued work and release the caller immediately.
    private val legacy by lazy {
        ThreadPoolExecutor(4, 4, 30L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(8))
            .apply { allowCoreThreadTimeOut(true) }
    }

    suspend fun request(context: Context, key: String): Geo? {
        val service = Geocoder(context.applicationContext, Locale("cs", "CZ"))
        return if (Build.VERSION.SDK_INT >= 33) modern(service, key) else blocking(service, key)
    }

    private fun Address?.point(): Geo? {
        if (this == null || !hasLatitude() || !hasLongitude()) return null
        return try { Geo(latitude, longitude) } catch (_: IllegalArgumentException) { null }
    }

    @RequiresApi(33)
    private suspend fun modern(service: Geocoder, key: String): Geo? =
        suspendCancellableCoroutine { waiter ->
            val closed = AtomicBoolean()
            fun deliver(point: Geo?) {
                if (closed.compareAndSet(false, true)) waiter.resume(point)
            }
            // GeocodeListener exposes no cancellation handle. Ignore late responses.
            waiter.invokeOnCancellation { closed.set(true) }
            if (!waiter.isActive) return@suspendCancellableCoroutine
            service.getFromLocationName(key, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) = deliver(addresses.firstOrNull().point())
                override fun onError(errorMessage: String?) = deliver(null)
            })
        }

    @Suppress("DEPRECATION")
    private suspend fun blocking(service: Geocoder, key: String): Geo? =
        suspendCancellableCoroutine { waiter ->
            val task = FutureTask<Unit> {
                val point = try { service.getFromLocationName(key, 1)?.firstOrNull().point() }
                    catch (_: Exception) { null }
                if (waiter.isActive) waiter.resume(point)
            }
            waiter.invokeOnCancellation {
                task.cancel(true)
                legacy.remove(task)
            }
            if (waiter.isActive) try {
                legacy.execute(task)
            } catch (_: RejectedExecutionException) {
                waiter.resume(null)
            }
        }
}
