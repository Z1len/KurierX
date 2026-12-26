package cz.courierledger.addresses

import cz.courierledger.fuel.Geo
import org.junit.Assert.*
import org.junit.Test

class AddressCorrectionTest {
    private val wrong = "Přičnao 123/4, Město"
    private val right = "Příčná 123/4, Město"
    private val door = AddressPin(PinKind.ENTRANCE, Geo(50.001, 14.002))
    private val parking = AddressPin(PinKind.PARKING, Geo(50.001, 14.003), shared = true)

    @Test fun correctedMarkMatchesTheNextScanWithoutPublishingPrivateFields() {
        val saved = Mark(wrong, setOf(Flag.WALK), "Угловой вход", listOf(door))
        val merged = AddressCorrection.merge(right, Mark(right), saved, null)
        assertEquals(saved.copy(address = right), merged)
        assertNotEquals(AddressHints.id(wrong), AddressHints.id(merged.address))
        assertEquals(AddressHints.id("PRICNA 123/4 Mesto"), AddressHints.id(merged.address))
        assertNotEquals(AddressHints.id("PRICNA 123/5 Mesto"), AddressHints.id(merged.address))
        assertTrue(merged.published.isEmpty())
    }

    @Test fun existingAddressKeepsItsOwnAnswersBothNotesAndPreferredDoor() {
        val oldDoor = door.copy(id = "existing")
        val current = Mark(right, setOf(Flag.HOUSE, Flag.LIFT), "A".repeat(180),
            listOf(oldDoor), setOf(Flag.WALK))
        val incoming = Mark(wrong, setOf(Flag.FLATS, Flag.NO_LIFT, Flag.PARKING), "B".repeat(180),
            listOf(door))
        val merged = AddressCorrection.merge(right, current, incoming, null)
        assertEquals(setOf(Flag.HOUSE, Flag.LIFT, Flag.PARKING), merged.tags)
        assertEquals(setOf(Flag.WALK), merged.published)
        assertEquals(current.note + "\n" + incoming.note, merged.note)
        assertEquals(listOf(door, oldDoor), merged.pins)
    }

    @Test fun onlyOwnPublishedPointsAreCandidatesAndDeletedOnesStayDeleted() {
        val theirs = parking.copy(id = "theirs", mine = false)
        val old = Mark(wrong, setOf(Flag.HOUSE), "Личное", listOf(door, parking),
            published = setOf(Flag.WALK))
        val ids = AddressCorrection.sharedPinIds(old, listOf(theirs, parking))
        assertEquals(setOf(parking.id), ids)
        val result = AddressCorrection.merge(right, Mark(right), old,
            MovedPublication(listOf("FLATS"), emptyList()))
        assertEquals(listOf(door), result.pins)
        assertEquals(setOf(Flag.FLATS), result.published)
        assertEquals(old.tags, result.tags)
    }

    @Test fun mergeExistingAndIncomingPublicationsWithoutLosingLegacyLabels() {
        val destination = listOf("FLOOR", "LIFT", "HOUSE")
        val original = listOf("PARKING", "WALK", "NO_LIFT", "FLATS", "HARD", "PARKING")
        val labels = AddressCorrection.publishedFlags(destination, original)
        assertEquals(destination + listOf("PARKING", "WALK", "HARD"), labels)
        assertEquals(labels, AddressCorrection.publishedFlags(labels, emptyList()))
        val published = MovedPublication(labels, listOf(parking))
        val source = Mark(wrong, note = "Один вход", pins = listOf(door, parking))
        val merged = AddressCorrection.merge(right, Mark(right, note = source.note), source, published)
        assertEquals(source.note, merged.note)
        assertEquals(setOf(Flag.LIFT, Flag.HOUSE, Flag.PARKING, Flag.WALK), merged.published)
        assertTrue(merged.tags.isEmpty())
        assertEquals(listOf(door, parking), merged.pins)
        assertEquals(merged, AddressCorrection.merge(right, merged, source, published))
    }
}
