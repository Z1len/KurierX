package cz.courierledger.ui

import cz.courierledger.ocr.OcrLine
import cz.courierledger.trips.Card
import cz.courierledger.trips.ListCapture
import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.RouteCheck
import cz.courierledger.trips.ScanVotes
import cz.courierledger.trips.Stop
import org.junit.Assert.*
import org.junit.Test

class ScannerFeedbackTest {
    private val feed = RecentConfirmations()
    private val tracker = ScannerTracker()
    private val cards = listOf("Sever", "Západ", "Kruh", "Květ", "Javor", "Kámen", "Modrá").mapIndexed { i, surname ->
        Card("Testovací ${i+1}/2, Město 10000", i + 1, firstName = "Test", lastName = surname)
    }

    private fun located(index: Int, top: Int, card: Card = cards[index]) =
        LocatedCard(card, OcrLine(card.address, 50, top, 460, top + 110, null))

    @Test fun listShowsOnlyRealInsertionsAndRenumbersEarlierCaptures() {
        val camera = ListCapture()
        var saved = emptyList<Stop>()
        fun change(vararg items: LocatedCard): List<IndexedValue<Stop>> {
            val next = camera.read(saved, items.toList(), 7, 540, 1000).rows
            return feed.list(saved, next).also { saved = next }
        }
        val second = located(1, 200)
        assertTrue(change(second).isEmpty()) // preview only
        assertEquals(listOf(0), change(second).map { it.index })
        val first = located(0, 40)
        change(first, second)
        val inserted = change(first, second)
        assertEquals(listOf(1, 0), inserted.map { it.index })
        assertEquals(listOf(cards[1].address, cards[0].address), inserted.map { it.value.address })
        assertEquals(inserted, change())
        assertEquals(inserted, change(second))
        val next = (2..5).map { located(it, 40 + (it - 2) * 175) }.toTypedArray()
        change(*next)
        assertEquals(listOf(2, 3, 4, 5), change(*next).map { it.index })
        assertEquals(listOf(2, 3, 4, 5), change(first).map { it.index })
    }

    @Test fun reopeningDoesNotGuessScanOrderFromExistingRows() {
        val existing = cards.take(5).map { it.stop() }
        assertTrue(feed.list(existing, existing).isEmpty())
        val next = existing + cards.last().stop()
        assertEquals(listOf(5), feed.list(existing, next).map { it.index })
    }

    @Test fun enrichedFieldsUpdateExistingEntriesAndTwinsRemainSeparate() {
        val unknown = Stop("Testovací 7/2", bags = -1)
        val initial = listOf(unknown, cards[2].stop())
        feed.list(emptyList(), initial)
        val complete = listOf(cards[6].stop(), cards[2].stop(), cards[2].stop())
        val latest = feed.list(initial, complete)
        assertEquals(listOf(0, 1, 2), latest.map { it.index })
        assertEquals(complete, latest.map { it.value })
        val richer = complete.toMutableList().apply { set(0, first().copy(floor = "5")) }
        assertEquals("5", feed.list(complete, richer).first().value.floor)
    }

    @Test fun historyKeepsFrameOrderAndOriginalNumbersEvenForZeroTips() {
        val votes = ScanVotes()
        var saved = cards.map { it.stop() }.toMutableList().apply {
            this[1] = this[1].copy(cancelled = true)
            this[2] = this[2].copy(tip = 200L)
        }.toList()
        fun read(vararg order: Int): List<IndexedValue<Stop>> {
            val accepted = votes.cards(order.map { i -> cards[i].copy(tip = i * 100L) }, true)
            val next = RouteCheck.reconcile(saved, accepted)
            return feed.history(saved, next, accepted).also { saved = next }
        }
        assertTrue(read(6, 5, 2).isEmpty())
        assertEquals(listOf(6, 5), read(6, 5, 2).map { it.index })
        assertEquals(listOf(6, 5), read(6, 5, 2).map { it.index })
        read(3, 1, 4, 0)
        val recent = read(3, 1, 4, 0)
        assertEquals(listOf(5, 3, 4, 0), recent.map { it.index })
        assertEquals(0L, recent.last().value.tip)
        assertEquals(recent, read(5, 6, 2))
    }

    @Test fun anAmbiguousHistoryCardCannotChangeTheOrderOfValidConfirmations() {
        val a = cards[0].copy(tip = 0L)
        val b = a.copy(lastName = "Jiný")
        val before = listOf(a.stop(), b.stop())
        val votes = listOf(a.copy(firstName = "", lastName = ""), b, a)
        val after = RouteCheck.reconcile(before, votes)
        assertEquals(listOf(1, 0), feed.history(before, after, votes).map { it.index })
    }

    @Test fun conflictingOrEarlierHistoryCannotEnterThePanel() {
        val original = cards.map { it.stop() }
        val readings = listOf(cards[0].copy(tip = 0L), cards[1].copy(tip = 10L), cards[1].copy(tip = 5L))
        val unchanged = RouteCheck.reconcile(original, readings, setOf(cards[0].key))
        assertTrue(feed.history(original, unchanged, readings).isEmpty())
    }

    @Test fun streetAndHouseKeepCzechSuffixAndDropTownAndPostcode() {
        assertEquals("Dlouhá ulice" to "126/7a", scannerStreet("Dlouhá ulice 126/7a, Město 10000"))
        assertEquals("17. listopadu" to "8", scannerStreet("17. listopadu 8 Praha 110 00"))
        assertEquals("U Parku" to "15/2", scannerStreet("U Parku 15 / 2, Město"))
        assertEquals("Neúplná" to "", scannerStreet("Neúplná"))
    }

    private fun frame(now: Long, vararg items: LocatedCard, done: Set<Int> = emptySet(),
                      hidden: Set<Int> = emptySet(), width: Int = 540) =
        tracker.update(items.toList(), done.associateWith { i ->
            items[i].card.let { it.stop().copy(tip = it.tip) }
        }, hidden, width, 1000, now).boxes

    @Test fun tinyDriftIsIgnoredModerateDriftDampedAndScrollSnapsImmediately() {
        assertFalse(frame(0, located(0, 100)).single().accepted)
        val accepted = frame(100, located(0, 101), done = setOf(0)).single()
        assertTrue(accepted.accepted)
        assertEquals(100f, accepted.top, .01f)
        val shifted = frame(200, located(0, 119), done = setOf(0)).single()
        assertTrue(shifted.top > 100 && shifted.top < 119)
        assertEquals(440f, frame(300, located(0, 440), done = setOf(0)).single().top, .01f)
        assertTrue(frame(380).isEmpty()) // do not park a green outline mid-scroll
    }

    @Test fun alternatingIdentitiesDoNotPulseOrTransferConfirmationByLocation() {
        val original = located(0, 100)
        val other = located(0, 100, cards[0].copy(firstName = "Jiný"))
        assertTrue(frame(0, original, done = setOf(0)).single().accepted)
        repeat(5) {
            assertFalse(frame(100L + 200 * it, other).single().accepted)
            assertFalse(frame(200L + 200 * it, original, done = setOf(0)).single().accepted)
        }
        assertTrue(frame(1500, original, done = setOf(0)).single().accepted)
        assertFalse(frame(1600, original).single().accepted)
        assertFalse(frame(1700, original, done = setOf(0)).single().accepted)
        assertTrue(frame(2100, original, done = setOf(0)).single().accepted)
    }

    @Test fun aShortGapIsBridgedButNotAReplacementOrAStalledCamera() {
        val item = located(0, 350)
        val accepted = frame(0, item, done = setOf(0))
        assertEquals(accepted, frame(110))
        assertTrue(tracker.expire(350).boxes.isEmpty())
        frame(500, item, done = setOf(0))
        val new = frame(600, located(1, 355), located(1, 360), hidden = setOf(1))
        assertFalse(new.single().accepted)
        assertTrue(tracker.expire(1700).boxes.isEmpty())
        frame(1800, item, done = setOf(0))
        assertTrue(frame(1900, width = 1000).isEmpty())
        frame(2000, item, done = setOf(0))
        tracker.clear()
        assertTrue(frame(2100).isEmpty())
    }

    @Test fun clippingTheTownDoesNotInvalidateAnAcceptedIdentity() {
        val confirmed = mapOf(0 to cards[0].stop())
        val full = located(0, 100)
        val clipped = located(0, 101, cards[0].copy(address = cards[0].address.substringBefore(',')))
        val first = tracker.update(listOf(full), confirmed, emptySet(), 540, 1000, 0)
        val next = tracker.update(listOf(clipped), confirmed, emptySet(), 540, 1000, 90)
        assertEquals(first.boxes, next.boxes)
        assertTrue(next.boxes.single().accepted)
    }

    @Test fun checkAndSmoothingFollowIdentityAcrossOcrReordering() {
        frame(0, located(0, 100), located(1, 400), done = setOf(0))
        val reordered = frame(100, located(1, 409), located(0, 110), done = setOf(1))
        assertFalse(reordered[0].accepted)
        assertTrue(reordered[1].accepted)
        assertTrue(reordered[0].top in 401f..408f && reordered[1].top in 101f..109f)
    }
}
