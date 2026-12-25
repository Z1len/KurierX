package cz.courierledger.fuel

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** In-process only. Never persist addresses or full routes. A hit does not renew the TTL. */
internal class FinderCache<K : Any, V : Any>(
    private val capacity: Int, private val ttlMs: Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private class Entry<V>(val value: V, val time: Long, val lifetime: Long)
    private val recent = LinkedHashMap<K, Entry<V>>(capacity, .75f, true)
    private val pending = ConcurrentHashMap<K, FutureTask<V>>()

    @Synchronized operator fun get(key: K): V? {
        val entry = recent[key] ?: return null
        if (now() - entry.time < entry.lifetime) return entry.value
        recent.remove(key)
        return null
    }

    operator fun set(key: K, value: V) = put(key, value)

    @Synchronized fun put(key: K, value: V, ttl: Long = ttlMs) {
        if (ttl <= 0L) { recent.remove(key); return }
        recent[key] = Entry(value, now(), minOf(ttl, ttlMs))
        if (recent.size > capacity) recent.remove(recent.keys.first())
    }

    // Only on IO workers. The map and the fuel search share one geocoder call per address.
    fun load(key: K, lookup: () -> V): V {
        get(key)?.let { return it }
        val fresh = FutureTask<V> { get(key) ?: lookup().also { set(key, it) } }
        val other = pending.putIfAbsent(key, fresh)
        try {
            if (other == null) fresh.run()
            return (other ?: fresh).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (other == null) pending.remove(key, fresh)
        }
    }
}

internal data class SearchKey(val origin: String, val stops: List<String>, val brands: Set<String>) {
    companion object {
        fun create(start: Geo, stops: List<String>, brands: Set<String>) =
            SearchKey(start.coord(), stops.map { it.trim() }, brands.toSet())
    }
}
