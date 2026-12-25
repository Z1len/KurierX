package cz.courierledger.addresses

import org.junit.Assert.*
import org.junit.Test

class AddressHintsTest {
    @Test fun formattingDoesNotChangeTheBuilding() {
        val hash = AddressHints.id("Příčná 123/4, Město 100 01")
        assertTrue(hash.matches(Regex("[0-9a-f]{64}")))
        assertEquals(hash, AddressHints.id("PRICNA 123/4 Mesto 10001"))
        assertNotEquals(hash, AddressHints.id("Příčná 4/123, Město 100 01"))
        assertNotEquals(hash, AddressHints.id("Příčná 123/4, Město 100 02"))
    }

    @Test fun preserveAccountCaseAndSeparateGuest() {
        assertNotEquals(AddressHints.account("test"), AddressHints.account("TEST"))
        assertNotEquals(AddressHints.account(null), AddressHints.account("local"))
    }

    @Test fun excludesContradictoryOrUnknownTags() {
        val mine = AddressHints.toggle(setOf(Flag.NO_LIFT, Flag.WALK), Flag.LIFT)
        assertEquals(setOf(Flag.LIFT, Flag.WALK), mine)
        assertEquals(setOf(Flag.WALK), AddressHints.toggle(mine, Flag.LIFT))
        assertEquals(setOf(Flag.HOUSE), AddressHints.toggle(setOf(Flag.FLATS), Flag.HOUSE))
        assertEquals(setOf(Flag.WALK), AddressHints.decode(listOf("WALK", "WALK", "custom", 4)))
    }

    @Test fun requireExplicitTypeAndMatchStreetAndFullHouseNumber() {
        val address = "Testovací 123/4, Město"
        val building = mapOf("addr:street" to "Testovací", "addr:housenumber" to "123/4", "building" to "apartments")
        assertEquals(Flag.FLATS, AddressHints.building(address, building))
        assertNull(AddressHints.building("Jiná 123/4", building))
        assertNull(AddressHints.building(address, building + ("addr:housenumber" to "123")))
        assertNull(AddressHints.building(address, building + ("building" to "yes")))
        assertNull(AddressHints.inText(address))
        assertEquals(Flag.HOUSE, AddressHints.inText("Rodinný dům, Modrá 2"))
    }
}
