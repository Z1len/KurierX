package cz.courierledger.fuel

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FinderCacheTest {
    private val a = Geo(49.95, 14.81)
    private val b = Geo(50.02, 14.89)

    @Test fun lookupIsSharedBoundedAndExpiresFromOriginalLoad() {
        var clock = 0L
        val cache = FinderCache<String, Geo>(2, 1000L) { clock }
        assertEquals(a, cache.load("first") { a })
        cache["second"] = b
        clock = 900L
        assertEquals(a, cache.load("first") { error("must be a hit") })
        cache["third"] = b
        assertNull(cache["second"])
        assertEquals(a, cache["first"])
        clock = 1000L
        assertNull(cache["first"])
        assertEquals(b, cache["third"])
    }

    @Test fun shorterTileFreshnessIsRespectedAndLongerValuesStayBounded() {
        var clock = 0L
        val cache = FinderCache<String, Geo>(4, 1000L) { clock }
        cache.put("short", a, 50L)
        cache.put("long", b, Long.MAX_VALUE)
        cache.put("discard", a)
        cache.put("discard", a, 0L)
        assertNull(cache["discard"])
        clock = 51L
        assertNull(cache["short"])
        assertEquals(b, cache["long"])
        clock = 1001L
        assertNull(cache["long"])
    }

    @Test fun concurrentRequestsForTheSameAddressUseOneLookup() {
        val cache = FinderCache<String, Geo>(8, 60_000L)
        val count = AtomicInteger()
        val workers = Executors.newFixedThreadPool(3)
        val ready = CountDownLatch(3)
        try {
            val tasks = List(3) {
                workers.submit<Geo> {
                    ready.countDown()
                    check(ready.await(5, TimeUnit.SECONDS))
                    cache.load("Test 1") {
                        count.incrementAndGet()
                        a
                    }
                }
            }
            tasks.forEach { assertEquals(a, it.get(8, TimeUnit.SECONDS)) }
            assertEquals(1, count.get())
        } finally { workers.shutdownNow() }
    }

    @Test fun aFailureDoesNotPoisonNextAttempt() {
        val cache = FinderCache<String, Geo>(2, 5000L)
        assertThrows(IllegalStateException::class.java) {
            cache.load("A") { error("offline") }
        }
        assertEquals(a, cache.load("A") { a })
    }

    @Test fun failedOrReorderedStopsNeverReuseADifferentRoute() {
        val stops = mutableListOf("First", "Second", "Second")
        val euro = setOf("EuroOil")
        val original = SearchKey.create(a, stops, euro)
        stops.removeAt(stops.lastIndex)
        assertNotEquals(original, SearchKey.create(a, stops, euro))
        assertNotEquals(original, SearchKey.create(b, original.stops, euro))
        assertNotEquals(original, SearchKey.create(a, original.stops, setOf("RobinOil")))
        assertNotEquals(original, SearchKey.create(a, original.stops.reversed(), euro))
        assertEquals(original, SearchKey.create(a, listOf("First ", "Second", " Second"), euro))
    }

    @Test fun repeatedAddressesAreLookedUpOnceAndRestoredInOrder() {
        val count = AtomicInteger()
        val stops = runBlocking {
            resolveStops(listOf("B", "A", "B ", "A")) {
                count.incrementAndGet()
                if (it == "A") a else b
            }
        }
        assertEquals(listOf(b, a, b, a), stops)
        assertEquals(2, count.get())
    }

    @Test fun anUnresolvedAddressReportsEveryAffectedRow() {
        val e = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                resolveStops(listOf("Unknown", "A", "Unknown")) {
                    if (it == "A") a else error("unresolved")
                }
            }
        }
        assertTrue(e.message.orEmpty().contains("№ 1, 3"))
    }
}
