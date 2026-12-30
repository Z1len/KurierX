package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Test

/** Replay synthetic camera observations through the same list reader as the live view.
 * The expected count deliberately leaves free slots so a duplicate cannot hide at the cap.
 */
class ListCaptureTest {
    private val reader = ListCapture()
    private var rows = emptyList<Stop>()
    private val a = Card("Smyšlená 123/4, Testov 10000", 3, firstName = "Eva", lastName = "Vzorová",
        window = "06:00 – 07:00", floor = "3", suggestedTip = 1500L)
    private val b = a.copy(address = "Pokusná 85, Testov 10000", bags = 6, firstName = "Jan",
        lastName = "Zkušební", floor = "1", suggestedTip = 0L)
    private val c = a.copy(address = "Ukázková 21, Testov 10000", firstName = "Iva",
        lastName = "Modelová", floor = "7", bags = 2)

    private fun box(card: Card, y: Int = 480, dx: Int = 0) = LocatedCard(card,
        OcrLine(card.address, 150 + dx, y, 850 + dx, y + 280, .95f))

    private fun read(vararg cards: LocatedCard) {
        rows = reader.read(rows, cards.toList(), 60, 1080, 1920).rows
    }

    private fun hold(vararg cards: LocatedCard) = repeat(5) { read(*cards) }
    private fun loseFocus() = repeat(6) { read() }

    @Test fun horizontalWobbleAndLostFocusNeverCreateANewOrder() {
        hold(box(a))
        assertEquals(listOf(a.stop()), rows)
        val variants = listOf(
            a,
            a.copy(address = "Smyšlená 123/4, Testov 100 00"),
            a.copy(address = "Smyšlena 123/4, Testov 10000"),
            a.copy(address = "Smyštená 123/4, Testov 10000"),
            a.copy(address = "Smyšlená 123/4, Testov 10008"),
            a.copy(lastName = "Vzorovx", bags = UNKNOWN_BAGS)
        )
        repeat(24) { pass ->
            loseFocus()
            val observed = variants[pass % variants.size]
            for (dx in listOf(-64, 18, 96, 27, -85)) {
                read(box(observed, y = 480 + dx / 10, dx = dx))
                assertEquals("pass=$pass, dx=$dx", listOf(a.stop()), rows)
            }
        }
    }

    @Test fun doubtfulDigitCannotChangeTheSavedStopOrCreateAnotherOne() {
        hold(box(a))
        loseFocus()
        hold(box(a.copy(address = "Smyšlená 128/4, Testov 10000"), y = 477, dx = -70))
        assertEquals(listOf(a.stop()), rows)
        hold(box(a, dx = 65))
        assertEquals(listOf(a.stop()), rows)
    }

    @Test fun repeatedCompleteFingerprintsStayOneAcrossSeparatePhysicalRows() {
        hold(box(a), box(a, y = 488, dx = 12))
        assertEquals(listOf(a.stop()), rows)
        loseFocus()
        hold(box(a), box(a, y = 965))
        assertEquals(listOf(a.stop()), rows)
        loseFocus()
        hold(box(a, y = 455, dx = 50), box(a, y = 944, dx = 50))
        assertEquals(listOf(a.stop()), rows)
    }

    @Test fun twoCustomersAtOneHouseCanAppearOnSeparateScreens() {
        val neighbour = b.copy(address = a.address)
        hold(box(a, y = 920))
        hold(box(a, y = 340))
        loseFocus()
        hold(box(neighbour, y = 865))
        assertEquals(listOf(a.stop(), neighbour.stop()), rows)
        hold(box(a), box(neighbour, y = 950))
        assertEquals(listOf(a.stop(), neighbour.stop()), rows)
    }

    @Test fun newCustomerAtSameScreenPositionIsNotBlockedAfterAFastScroll() {
        hold(box(a))
        loseFocus()
        hold(box(b, dx = -8))
        hold(box(c, dx = 10))
        assertEquals(listOf(a.stop(), b.stop(), c.stop()), rows)
        loseFocus()
        hold(box(a, dx = 60))
        assertEquals(listOf(a.stop(), b.stop(), c.stop()), rows)
    }

    @Test fun aClearerReadingCanCompleteAnExistingStop() {
        val clipped = a.copy(bags = UNKNOWN_BAGS, floor = "", suggestedTip = null)
        hold(box(clipped))
        assertEquals(listOf(clipped.stop()), rows)
        loseFocus()
        hold(box(a, dx = 25))
        assertEquals(listOf(a.stop()), rows)
        hold(box(clipped))
        assertEquals(listOf(a.stop()), rows)
    }

    @Test fun aNoisyReturnToAnEarlierPageCannotStealASlotFromANewCustomer() {
        hold(box(a), box(b, y = 970))
        hold(box(b), box(c, y = 970))
        loseFocus()
        val typo = a.copy(address = "Smyšlenx 123/4, Testov 10000")
        hold(box(typo, dx = 60), box(b, y = 966, dx = 60))
        assertEquals(listOf(a.stop(), b.stop(), c.stop()), rows)
    }

    @Test fun fiftyStopsRemainInOrderAcrossOverlappingPagesAndReverseScroll() {
        val cards = (1..50).map { n ->
            val customer = listOf(a, b, c)[n % 3]
            customer.copy(address = "Testovací ${100 + n}/$n, Testov 10000", bags = n % 8)
        }
        val pages = cards.windowed(2)
        for ((i, page) in (pages + pages.reversed()).withIndex()) {
            if (i % 7 == 0) loseFocus()
            hold(box(page.first()), box(page.last(), y = 965))
        }
        assertEquals(cards.map { it.stop() }, rows)
    }

    @Test fun warningDoesNotPretendAChangedHouseNumberWasReadExactly() {
        hold(box(a))
        loseFocus()
        val odd = a.copy(address = "Smyšlená 129/4, Testov 10000", bags = 6)
        repeat(4) {
            val replay = reader.read(rows, listOf(box(odd, dx = 42)), 18, 1080, 1920)
            assertEquals(listOf(a.stop()), replay.rows)
            assertEquals(0, replay.uncertain[0])
            assertEquals(null, replay.slots.single())
        }
        val clean = reader.read(rows,listOf(box(a)),18,1080,1920)
        assertEquals(0,clean.slots.single())
        assertEquals(emptyMap<Int,Int>(), clean.uncertain)
        // The same names can actually occur at two nearby house numbers.
        hold(box(a), box(odd, y = 970))
        assertEquals(listOf(a.stop(),odd.stop()),rows)
    }

    @Test fun scrollingConfirmedByAnOverlappingOrderAllowsTheNextHouse() {
        val first = a.copy(address = "Testovací 21")
        val second = a.copy(address = "Testovací 22")
        val third = a.copy(address = "Testovací 23")
        hold(box(first),box(second,y=940))
        loseFocus()
        hold(box(second),box(third,y=940))
        assertEquals(listOf(first.stop(),second.stop(),third.stop()), rows)
    }

    @Test fun overlappingReadsDoNotGetTwoVotesInOneFrame() {
        val duplicate = box(a, y=489, dx=8)
        val frame = listOf(box(a),duplicate)
        val once = reader.read(rows,frame,18,1080,1920)
        assertEquals(emptyList<Stop>(),once.rows)
        assertEquals(1, once.hidden.size)
        val twice = reader.read(rows, frame, 18, 1080, 1920)
        assertEquals(listOf(a.stop()),twice.rows)
        assertEquals(listOf(0),twice.slots.filterNotNull())
    }

    @Test fun ambiguousReadingAfterReopenDoesNotCreateAThirdOrder() {
        val existing = listOf(a.stop(),a.stop())
        val noisy = a.copy(address="Smyštená 123/4, Testov 10000")
        repeat(5) {
            val result = reader.read(existing,listOf(box(noisy)),18,1080,1920)
            assertEquals(existing,result.rows)
            assertEquals(setOf(0),result.uncertain.keys)
            assertEquals(null,result.uncertain[0])
        }
    }

    @Test fun rnRecoveryDoesNotRequireTwoSightingsOfTheInitialMistake() {
        val wrong = a.copy(lastName = "Nomová")
        val clear = wrong.copy(lastName = "Nornová")
        read(box(wrong))
        read(box(wrong.copy(firstName = "", lastName = "")))
        assertEquals(listOf(wrong.stop()), rows)

        read(box(clear))
        assertEquals(listOf(wrong.stop()), rows)
        read(box(clear))
        assertEquals(listOf(clear.stop()), rows)
    }

    @Test fun rnRecoveryCanCompleteAnEarlierMissingTip() {
        val wrong = a.copy(lastName = "Nomová", suggestedTip = null)
        val clear = wrong.copy(lastName = "Nornová", suggestedTip = 1500L)
        repeat(2) { read(box(wrong)) }
        assertEquals(listOf(wrong.stop()), rows)

        // Two crops of one camera frame are still only one observation.
        read(box(clear), box(clear, y = 489, dx = 8))
        assertEquals(listOf(wrong.stop()), rows)
        read(box(clear))
        assertEquals(listOf(clear.stop()), rows)
        val confirmed = reader.read(rows, listOf(box(clear)), 60, 1080, 1920)
        assertEquals(listOf(0), confirmed.slots)
        assertEquals(emptyMap<Int, Int?>(), confirmed.uncertain)
    }

    @Test fun rnRecoveryNeedsTwoMatchingCompleteFingerprints() {
        val wrong = a.copy(lastName = "Nomová", suggestedTip = null)
        val clear = wrong.copy(lastName = "Nornová", suggestedTip = 1500L)
        repeat(2) { read(box(wrong)) }
        read(box(clear))
        read(box(clear.copy(suggestedTip = 2500L)))
        read(box(clear.copy(bags = a.bags + 1)))
        assertEquals(listOf(wrong.stop()), rows)
        repeat(2) { read(box(clear)) }
        assertEquals(listOf(clear.stop()), rows)
    }

    @Test fun rnRecoveryNeverChangesLoadedManualOrIncompatibleRows() {
        val wrong = a.copy(lastName = "Nomová")
        val clear = wrong.copy(lastName = "Nornová")
        for (prior in listOf(wrong.stop(), wrong.copy(suggestedTip = null).stop())) {
            val freshReader = ListCapture()
            var saved = listOf(prior)
            repeat(6) { saved = freshReader.read(saved, listOf(box(clear)), 60, 1080, 1920).rows }
            assertEquals(listOf(prior), saved)
        }

        for (incompatible in listOf(clear.copy(bags = a.bags + 1),
                clear.copy(suggestedTip = 2500L), clear.copy(address = a.address.substringBefore(',')))) {
            val freshReader = ListCapture()
            var saved = emptyList<Stop>()
            repeat(2) { saved = freshReader.read(saved, listOf(box(wrong)), 60, 1080, 1920).rows }
            repeat(6) { saved = freshReader.read(saved, listOf(box(incompatible)), 60, 1080, 1920).rows }
            assertEquals(listOf(wrong.stop()), saved)
        }
    }

    @Test fun anonymousExactAddressCanFillMissingBagsWithoutChangingSavedText() {
        val saved = a.stop().copy(bags = UNKNOWN_BAGS, suggestedTip = null,
            window = "07:00 – 08:00", floor = "9")
        val anonymous = a.copy(firstName = "", lastName = "", suggestedTip = null)
        val capture = ListCapture()
        var result = listOf(saved)
        repeat(2) { result = capture.read(result, listOf(box(anonymous)), 60, 1080, 1920).rows }
        assertEquals(listOf(saved.copy(bags = a.bags)), result)
    }

    @Test fun anonymousExactAddressCanFillOnlyTheMissingPreviewAmount() {
        val saved = a.stop().copy(suggestedTip = null, window = "07:00 – 08:00", floor = "9")
        val anonymous = a.copy(firstName = "", lastName = "")
        val capture = ListCapture()
        var result = listOf(saved)
        repeat(2) { result = capture.read(result, listOf(box(anonymous)), 60, 1080, 1920).rows }
        assertEquals(listOf(saved.copy(suggestedTip = a.suggestedTip)), result)
    }

    @Test fun anonymousConfirmationCompletesNumbersBeforeTheEarlierNameLeavesTheVoteWindow() {
        val initial = a.copy(bags = UNKNOWN_BAGS, suggestedTip = null)
        val numbers = a.copy(firstName = "", lastName = "", floor = "99", window = "10:00 – 11:00")
        repeat(2) { read(box(initial)) }
        read(box(numbers), box(numbers, y = 488))
        assertEquals(listOf(initial.stop()), rows)
        read(box(numbers))
        assertEquals(listOf(a.stop()), rows)
    }

    @Test fun twoAnonymousBagReadingsWorkEvenWhenTheTipHasScrolledOffScreen() {
        val initial = a.copy(bags = UNKNOWN_BAGS)
        repeat(2) { read(box(initial)) }
        repeat(2) { read(box(a.copy(firstName = "", lastName = "", suggestedTip = null))) }
        assertEquals(listOf(a.stop()), rows)
    }

    @Test fun anonymousNeighboursCannotFillTheOnlySavedOrderOrCreateAPhantomOne() {
        val initial = a.copy(bags = UNKNOWN_BAGS, suggestedTip = null)
        val numbers = a.copy(firstName = "", lastName = "", suggestedTip = null)
        repeat(2) { read(box(initial)) }
        repeat(6) { read(box(numbers), box(numbers.copy(bags = 8), y = 980)) }
        assertEquals(listOf(initial.stop()), rows)
    }

    @Test fun surnameAloneCanBecomeAWholeNameButNeverADoubledSurname() {
        for (preview in listOf(a.suggestedTip, null)) {
            val clipped = a.copy(firstName = a.lastName, lastName = "", suggestedTip = preview)
            val capture = ListCapture()
            var result = emptyList<Stop>()
            fun scan(card: Card) {
                result = capture.read(result, listOf(box(card)), 60, 1080, 1920).rows
            }
            repeat(2) { scan(clipped) }
            scan(a)
            assertEquals(listOf(clipped.stop()), result)
            scan(a)
            assertEquals(listOf(a.stop()), result)
        }
    }

    @Test fun partialManualNamesAndUnrelatedTokensAreNeverJoinedWithAnotherName() {
        val clipped = a.copy(firstName = a.lastName, lastName = "")
        for (saved in listOf(clipped.stop(), clipped.stop().copy(addressEdited = true))) {
            val capture = ListCapture()
            var result = listOf(saved)
            repeat(5) { result = capture.read(result, listOf(box(a)), 60, 1080, 1920).rows }
            assertEquals(listOf(saved), result)
        }
        repeat(2) { read(box(clipped)) }
        repeat(5) { read(box(a.copy(firstName = "Jan", lastName = "Zkušební"))) }
        assertEquals(listOf(clipped.stop()), rows)
    }

    @Test fun anonymousNumericFillNeverUsesPartialAmbiguousManualOrConflictingRows() {
        val unknown = a.stop().copy(bags = UNKNOWN_BAGS, suggestedTip = null)
        val anonymous = a.copy(firstName = "", lastName = "", suggestedTip = null)
        val cases = listOf(
            listOf(unknown) to anonymous.copy(address = a.address.substringBefore(',')),
            listOf(unknown, unknown.copy(firstName = "Jan", lastName = "Zkušební")) to anonymous,
            listOf(unknown.copy(addressEdited = true)) to anonymous,
            listOf(unknown.copy(cancelled = true)) to anonymous,
            listOf(unknown.copy(cargo = "TEST123")) to anonymous,
            listOf(a.stop()) to anonymous.copy(bags = a.bags + 1),
            listOf(a.stop()) to anonymous.copy(suggestedTip = 2500L)
        )
        for ((saved, card) in cases) {
            val capture = ListCapture()
            var result = saved
            repeat(6) { result = capture.read(result, listOf(box(card)), 60, 1080, 1920).rows }
            assertEquals(saved, result)
        }
    }
}
