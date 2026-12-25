package cz.courierledger.fuel

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FinderGeocodingTest {
    private val point = Geo(49.82, 15.44)

    @Test fun cancellingOneScreenKeepsTheSharedLookupForTheOtherScreen() = runBlocking {
        withTimeout(5000L) {
            val service = FinderGeocoding()
            val started = CompletableDeferred<Unit>()
            val allowResult = CompletableDeferred<Unit>()
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                service.resolve("Point A") {
                    started.complete(Unit)
                    allowResult.await()
                    point
                }
            }
            started.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                service.resolve(" Point A ") { error("duplicate request") }
            }
            first.cancelAndJoin()
            allowResult.complete(Unit)
            assertEquals(point, second.await())
            assertEquals(point, service.cached("Point A"))
            assertEquals(point, service.resolve("Point A") { error("must be cached") })
        }
    }

    @Test fun lastObserverStopsWaitingAndFreesTheQueueForARetry() = runBlocking {
        withTimeout(5000L) {
            val service = FinderGeocoding(maxPending = 1)
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val job = launch {
                service.resolve("First") {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
            }
            started.await()
            val overflow = runCatching { service.resolve("Second") { point } }.exceptionOrNull()
            assertTrue(overflow is IllegalStateException)
            job.cancelAndJoin()
            stopped.await()
            assertNull(service.cached("First"))
            assertEquals(point, service.resolve("First") { point })
        }
    }

    @Test fun slowGeocoderFallsBackWithoutCancellingTheCaller() = runBlocking {
        withTimeout(5000L) {
            val service = FinderGeocoding(timeoutMs = 250L)
            val failure = runCatching { service.resolve("Slow") { awaitCancellation() } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertFalse(failure is CancellationException)
            assertNull(service.cached("Slow"))
            assertTrue(currentCoroutineContext().isActive)
        }
    }
}
