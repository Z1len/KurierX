package cz.courierledger.trips

import cz.courierledger.db.RouteType
import cz.courierledger.db.TripDraft
import cz.courierledger.db.Warehouse
import org.junit.Assert.*
import org.junit.Test

class ScanPlanTest {
    private val one = Stop("Testovací 8", 3, firstName = "Jan", lastName = "Test",
        suggestedTip = 1500L, window = "06:00 – 07:00", floor = "3")
    private val two = one.copy(firstName = "Eva", bags = UNKNOWN_BAGS, floor = "7", suggestedTip = 0L)
    private val three = Stop("Pokusná 11", 0)
    private val orders = listOf(one, two, three)
    private val plan = ScanPlan(42L, "ongoing", RouteType.REGION, Warehouse.LIBOC, 18, orders, 44.25)

    @Test fun saveCounterAndMileageBeforeTheFirstCustomerWithoutInventingAStop() {
        val blank = plan.copy(rows = emptyList(), count = 0, remainingKm = null)
        assertFalse(blank.hasPlan)
        assertTrue(blank.copy(count = 18).hasPlan)
        assertTrue(blank.copy(remainingKm = 0.0).hasPlan)
        val counter = plan.copy(rows = emptyList())
        assertTrue(counter.hasPlan)
        assertEquals(18, counter.expected)
        assertTrue(counter.rows.isEmpty())
        assertEquals(44.25, counter.remainingKm!!, 0.0)
        val corrected = counter.copy(remainingKm = 42.8, mileageEdited = true)
        val withClients = corrected.copy(rows = orders.moveOrder(1, 0))
        assertEquals(42.8, withClients.remainingKm!!, 0.0)
        assertTrue(withClients.mileageEdited)
    }

    @Test fun moveWholeOrdersEvenWhenTheirAddressMatches() {
        val result = orders.moveOrder(1, 0)
        assertSame(two, result[0])
        assertSame(one, result[1])
        assertEquals(orders, result.moveOrder(1, 0))
        assertEquals(orders.map { it.address }, result.map { it.address })
        assertEquals(listOf(UNKNOWN_BAGS, 3, 0), result.map { it.bags })
        assertEquals(listOf(0L, 1500L, null), result.map { it.suggestedTip })
        assertEquals(orders, listOf(one, two, three))
    }

    @Test fun moveToAnyPositionMaintainsRelativeOrderAndTheExactCount() {
        val customers = (0 until 50).map { one.copy(lastName = "Test $it") }
        for (start in customers.indices) for (end in customers.indices) {
            val moved = customers.moveOrder(start, end)
            assertEquals(50, moved.size)
            assertSame(customers[start], moved[end])
            assertEquals(customers, moved.moveOrder(end, start))
        }
        assertSame(customers, customers.moveOrder(-1, 0))
        assertSame(customers, customers.moveOrder(0, 50))
    }

    @Test fun draftOwnsItsShiftAndCannotReplaceAnActiveTrip() {
        val draft = TripDraft(42L, "ongoing", RouteType.REGION, Warehouse.LIBOC, 18, 0L, "[]")
        assertTrue(plan.canSaveOver(null))
        assertTrue(plan.canSaveOver(draft))
        assertFalse(plan.canSaveOver(draft.copy(shiftId = 41L)))
        assertFalse(plan.canSaveOver(draft.copy(token = "another")))
        assertFalse(plan.canSaveOver(draft.copy(startedAt = 123456789L)))
    }

    private val saved = TripDraft(42L, "ongoing", RouteType.REGION, Warehouse.LIBOC, 18, 0L, "[]")

    @Test fun matchingPlanPromotesOnlyTheVisibleDraft() {
        assertEquals(Departure.CREATE, departure(42L, plan.token, null))
        assertEquals(Departure.PROMOTE, departure(42L, plan.token, saved))
        assertEquals(Departure.CONFLICT, departure(42L, "stale", saved))
        assertEquals(Departure.CONFLICT, departure(42L, null, saved))
        assertEquals(Departure.CONFLICT, departure(41L, plan.token, saved))
    }

    @Test fun repeatedDepartureOnlyResumesTheSameTrip() {
        val active = saved.copy(startedAt = 123456789L)
        assertEquals(Departure.RESUME, departure(42L, plan.token, active))
        assertEquals(Departure.CONFLICT, departure(42L, null, active))
        assertEquals(Departure.CONFLICT, departure(42L, "another", active))
        assertEquals(Departure.CONFLICT, departure(41L, plan.token, active))
        assertFalse(plan.canSaveOver(active))
    }

    @Test fun clearingCountNeverMarksAPartialScanComplete() {
        val partial = plan.copy(rows = (1..5).map { Stop("Testovací $it", it) })
        assertEquals(18, partial.expected)
        for (invalid in listOf(0, 1, 4, 1000)) {
            val changed = partial.copy(count = invalid)
            assertEquals(0, changed.expected)
            assertEquals(partial.rows, changed.rows)
            assertThrows(IllegalArgumentException::class.java) {
                RouteCheck.validate(changed.rows, changed.expected, false)
            }
        }
        val corrected = partial.copy(count = 5)
        RouteCheck.validate(corrected.rows, corrected.expected, false)
    }

    @Test fun aReviewCannotChangeTheOriginalAddressesOrTheirOrder() {
        for (changed in listOf(
            orders.dropLast(1),
            orders.reversed(),
            listOf(one.copy(address = "Testovací 81"), two, three),
            listOf(one.copy(address = "TESTOVACÍ 8"), two, three)
        )) {
            assertThrows(IllegalArgumentException::class.java) { changed.requireOriginalAddresses(orders) }
        }
    }

    @Test fun aReviewStillAllowsCorrectionsAndTipReconciliation() {
        val updated = listOf(one.copy(firstName = "Eva", floor = "5", tip = 2500L), two.copy(bags = 6),
            three.copy(cancelled = true, cargo = "R-1234"))
        updated.requireOriginalAddresses(orders)
    }

    @Test fun explicitCorrectionTouchesOnlyTheChosenDeliveryAndRebuildsItsKey() {
        val edited = two.copy(address = "  Pokusná 11  ", bags = 4, tip = 2500L, cargo = "RX-301")
        val updated = orders.correctedStop(1, edited)
        assertSame(one, updated[0])
        assertSame(three, updated[2])
        assertEquals(edited.copy(address = "Pokusná 11", addressEdited = true), updated[1])
        assertEquals(three.key, updated[1].key)
        assertEquals(setOf(three.key), RouteCheck.repeats(updated))
        assertEquals(3, RouteCheck.delivered(updated).size)
        assertEquals("Pokusná 11", updated[1].toSavedOrder(1L, 2L, "pokusna 11").rawAddress)
        assertThrows(IllegalArgumentException::class.java) { orders.requireOriginalAddresses(updated) }
        updated.map { it.copy(tip = 1500L) }.requireOriginalAddresses(updated)
    }

    @Test fun addressCorrectionsSurviveRescanningAndDoNotAssignTipsFromTheOriginalTypo() {
        val typo = Stop("Zahradni 1l", bags = UNKNOWN_BAGS)
        val corrected = listOf(typo).correctedStop(0, typo.copy(address = "Zahradní 11"))
        val noisy = Card("Zahradní 11, Praha 10008", 3)
        val reread = RouteCheck.extend(corrected, listOf(noisy), 2)
        assertEquals("Zahradní 11", reread.single().address)
        assertEquals(3, reread.single().bags)
        assertTrue(reread.single().addressEdited)
        val oldCard = Card(typo.address, 3, tip = 5200L)
        assertEquals(reread, RouteCheck.reconcile(reread, listOf(oldCard)))
        val checked = RouteCheck.reconcile(reread, listOf(Card("Zahradni 11", 3, tip = 2700L)))
        assertEquals(reread.single().copy(tip = 2700L), checked.single())
    }

    @Test fun invalidChangesCannotRemoveOrAppendOrders() {
        assertThrows(DraftChanged::class.java) { orders.correctedStop(orders.size, one) }
        assertThrows(DraftChanged::class.java) { orders.correctedStop(-1, two) }
        for (invalid in listOf(" ", " ... ", "A".repeat(201))) {
            assertThrows(IllegalArgumentException::class.java) {
                orders.correctedStop(0, one.copy(address = invalid))
            }
        }
    }
}
