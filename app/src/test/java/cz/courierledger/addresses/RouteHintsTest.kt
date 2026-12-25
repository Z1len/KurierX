package cz.courierledger.addresses

import cz.courierledger.fuel.Geo
import org.junit.Assert.*
import org.junit.Test

class RouteHintsTest {
    @Test fun archivedLabelsDoNotCreateUnexplainedWarnings() {
        val tags = AddressHints.decode(listOf("HARD","FLOOR","STAIRS","ENTRANCE","HOUSE","LIFT"))
        assertEquals(setOf(Flag.HOUSE, Flag.LIFT), tags)
        assertFalse(RouteHint(tags = tags).difficult)
        for (warning in listOf(Flag.WALK, Flag.NO_LIFT, Flag.PARKING)) {
            assertTrue(RouteHint(tags = setOf(warning)).difficult)
        }
    }

    @Test fun anExplicitReportBeatsMapDataAndDoesNotLoseOtherFlags() {
        val tags = AddressHints.mergeTags(setOf(Flag.WALK), setOf(Flag.FLATS, Flag.LIFT),
            setOf(Flag.PARKING, Flag.NO_LIFT), Flag.HOUSE)
        assertEquals(setOf(Flag.WALK, Flag.FLATS, Flag.LIFT, Flag.PARKING), tags)
        assertEquals(setOf(Flag.HOUSE), AddressHints.mergeTags(emptySet(),emptySet(),setOf(Flag.HOUSE),Flag.FLATS))
        assertEquals(emptySet<Flag>(), AddressHints.mergeTags(emptySet(),emptySet(),setOf(Flag.HOUSE, Flag.FLATS),null))
    }

    @Test fun czechOrientationNumberAndAddressNodesCanMatch() {
        val tags = mapOf("addr:street" to "Žlutá", "addr:housenumber" to "124/6", "building" to "apartments")
        assertTrue(AddressHints.matches("Zluta 6, Testov",tags))
        assertTrue(AddressHints.matches("Žlutá 124/6, Testov", tags))
        assertFalse(AddressHints.matches("Žlutá 124/7, Testov", tags))
        assertFalse(AddressHints.matches("Žlutá 61, Testov", tags))
        assertFalse(AddressHints.matches("Zelená 6, Testov", tags))
    }

    @Test fun onlyContainingFootprintCanResolveAddressPoint() {
        val outline = listOf(Geo(50.0, 14.0), Geo(50.0,14.01), Geo(50.01,14.01), Geo(50.01,14.0), Geo(50.0,14.0))
        val building = Footprint(Flag.FLATS,outline)
        assertTrue(building.contains(Geo(50.001,14.002)))
        assertFalse(building.contains(Geo(50.001,14.011)))
        assertFalse(Footprint(Flag.FLATS,outline.dropLast(1)).contains(Geo(50.001,14.002)))
    }

    @Test fun officialCodesDoNotTurnUnknownLiftOrPrivateHouseIntoWarning() {
        val point = Geo(50.001,14.002)
        assertEquals(Flag.FLATS, fromRuian(point,6,9)?.type)
        assertEquals(Flag.NO_LIFT, fromRuian(point,6,2)?.lift)
        assertEquals(Flag.LIFT, fromRuian(point,6,1)?.lift)
        assertNull(fromRuian(point,6,9)?.lift)
        assertNull(fromRuian(point,7,2)?.lift)
        assertEquals(Flag.HOUSE, fromRuian(point,7,2)?.type)
        assertNull(fromRuian(point,3,1))
    }

    @Test fun distinctParkingSpotsBelongToOneMark() {
        val first = AddressPin(PinKind.PARKING, Geo(50.001,14.002))
        val second = AddressPin(PinKind.PARKING, Geo(50.001,14.003))
        val door = AddressPin(PinKind.ENTRANCE, Geo(50.001,14.004))
        val mark = Mark("Test 1", pins = listOf(first,second,door))
        assertEquals(3,mark.pins.distinctBy { it.id }.size)
        assertFalse(mark.empty)
        assertTrue(mark.copy(pins = emptyList()).empty)
    }
}
