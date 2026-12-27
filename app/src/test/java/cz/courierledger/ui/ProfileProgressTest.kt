package cz.courierledger.ui

import cz.courierledger.addresses.Flag
import cz.courierledger.db.OrderEntity
import cz.courierledger.db.RouteEntity
import cz.courierledger.db.RouteTotals
import cz.courierledger.db.RouteType
import cz.courierledger.db.ShiftEntity
import cz.courierledger.db.ShiftStatus
import cz.courierledger.db.Warehouse
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class ProfileProgressTest {
    private val current = YearMonth.of(2026, 12)
    private fun route(id: Long, date: String, n: Int, uid: String? = "A", type: RouteType = RouteType.OT) =
        RouteTotals(RouteEntity(id = id, shiftId = id, routeDate = date, routeType = type,
            warehouse = Warehouse.LIBOC, confirmed = true, accountUid = uid, finishedAt = 1L), n, n, 0, 0L)
    private fun delivery(id: Long, route: Long, address: String = "Rybna 3", bags: Int = 1, tip: Long = 0L) =
        OrderEntity(id = id, routeId = route, customerId = id, rawAddress = address,
            normalizedAddress = address, packages = bags, tipHellers = tip)

    @Test fun exactMilestonesAndNoTitlesBeforeFirstHundred() {
        assertEquals(-1, profileRankIndex(0))
        assertEquals(-1, profileRankIndex(99))
        listOf(100, 250, 500, 1000, 5000, 10000, 15000).forEachIndexed { index, threshold ->
            assertEquals(index - 1, profileRankIndex(threshold - 1))
            assertEquals(index, profileRankIndex(threshold))
        }
        assertEquals(6, profileRankIndex(Int.MAX_VALUE))
        assertEquals("Порядочный барбос", profileRanks[profileRankIndex(1000)].second)
        assertEquals(22, profileForms.size)
        assertEquals(1, profileForm(0))
        for (i in 1..22) {
            assertEquals((i - 1).coerceAtLeast(1), profileForm(i * 50 - 1))
            assertEquals(i, profileForm(i * 50))
        }
        assertEquals(22, profileForm(Int.MAX_VALUE))
    }

    @Test fun monthlyResetKeepsLifetimeRankAndEarnedItemsAfterCorrections() {
        val november = route(1, "2026-11-30", 900)
        val december = route(2, "2026-12-01", 100)
        val list = profileRoutes(listOf(december, november, december), "A", false)
        val progress = calculateProfile(list, emptyList(), emptyMap(), emptyMap(), emptyMap(), current, emptyMap())
        assertEquals(1000, progress.total)
        assertEquals(2, progress.form)
        assertEquals("2026-12-01", progress.unlocks[6])
        val reset = calculateProfile(list, emptyList(), emptyMap(), emptyMap(), emptyMap(),
            current.plusMonths(1), progress.unlocks)
        assertEquals(0, reset.monthly)
        assertEquals(1, reset.form)
        assertEquals(progress.rank, reset.rank)
        val corrected = calculateProfile(listOf(november), emptyList(), emptyMap(), emptyMap(), emptyMap(),
            current, reset.unlocks)
        assertEquals(900, corrected.total)
        assertEquals(profileRankIndex(900), corrected.rank)
        assertEquals("2026-12-01", corrected.unlocks[6])
    }

    @Test fun accountBoundaryDraftTrashLegacyAndRepeatScan() {
        val a = route(1, "2026-12-01", 10)
        val b = route(2, "2026-12-01", 50, "B")
        val legacy = route(3, "2026-10-12", 200, null)
        val rows = listOf(a, a, b, legacy,
            a.copy(route = a.route.copy(id = 4, confirmed = false)),
            a.copy(route = a.route.copy(id = 5, deletedAt = 1L)))
        assertEquals(listOf(a), profileRoutes(rows, "A", false))
        assertEquals(listOf(b), profileRoutes(rows, "B", false))
        assertEquals(listOf(legacy, a), profileRoutes(rows, "A", true))
        assertEquals(emptyList<RouteTotals>(), profileRoutes(rows, null, false))
    }

    @Test fun countsFactualDeliveriesAndBagsWithoutInventingLiftOrMileage() {
        val date = "2026-12-01"
        val rows = listOf(route(1, date, 1), route(2, date, 1, type = RouteType.REGION))
        val first = delivery(1, 1, bags = -1, tip = 500).copy(mergeGroupId = 12L)
        val second = delivery(2, 1, bags = 10, tip = 300).copy(mergeGroupId = 12L)
        val third = delivery(3, 2, "Rybna 31", tip = 400)
        val deleted = delivery(4, 2, bags = 100).copy(deletedAt = 1L)
        val live = ShiftEntity(1, date, 3, status = ShiftStatus.ACTIVE)
        val closed = live.copy(id = 2L, status = ShiftStatus.PARTIAL)
        val profile = calculateProfile(rows, listOf(live, closed),
            mapOf(1L to listOf(first, first, second), 2L to listOf(third, deleted)),
            mapOf(1L to 50.0, 2L to 50.0, 23L to 900.0),
            mapOf(("rybna 3" to date) to setOf(Flag.NO_LIFT)), current, emptyMap())
        assertEquals(2, profile.total)
        assertEquals(2, profile.values[ProfileMetric.TIPPED])
        assertEquals(1, profile.values[ProfileMetric.TIPDAYS])
        assertEquals(1, profile.values[ProfileMetric.SHIFTS])
        assertEquals(1, profile.values[ProfileMetric.BOTH])
        assertEquals(11, profile.values[ProfileMetric.BAGS])
        assertEquals(1, profile.values[ProfileMetric.REPEAT])
        assertEquals(1, profile.noLift)
        assertEquals(100, profile.values[ProfileMetric.DISTANCE])
        assertEquals(setOf(1,8,12,14,17,20,25,28), profile.unlocks.keys)
    }

    @Test fun wardrobeCollisionOnlyReplacesItemsInSameSlot() {
        assertEquals((1..30).toList(), profileAwards.map { it.id })
        assertEquals(32, profileSprites.size)
        assertTrue(profileSprites.all { it.left >= 0 && it.top >= 0 && it.left + it.width <= 1910 && it.top + it.height <= 1680 })
        val active = setOf(1,2,4,9,15)
        assertEquals(setOf(1,3,4,9,15), changeOutfit(active, 3))
        assertEquals(setOf(2,4,9,15), changeOutfit(active, 1))
        assertEquals(active, changeOutfit(active, 32))
    }
}
