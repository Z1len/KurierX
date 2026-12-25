package cz.courierledger.trips

import org.junit.Assert.*
import org.junit.Test

class LiveIdentityTest {
    private val a = Card("Smyšlená 9, Testov 10000", UNKNOWN_BAGS, firstName="Jan", lastName="Vzor")
    private val b = a.copy(firstName="Eva",lastName="Zkušební", bags=5, floor="4")
    private val names = RouteCheck.NameEvidence()
    private val votes = ScanVotes()
    private var rows = emptyList<Stop>()

    private fun scan(vararg cards: Card): List<Int?> {
        val frame = cards.toList()
        names.observe(frame)
        rows = RouteCheck.extend(rows, votes.cards(frame,false), 6, names)
        return RouteCheck.visibleSlots(rows,frame,false)
    }

    @Test fun twoCustomersSeenSeparatelyNeedTwoSightingsEach() {
        repeat(2) { scan(a) }
        assertNull(scan(b).single())
        assertEquals(listOf(a.stop()),rows)
        assertEquals(listOf(1),scan(b))
        repeat(3) { scan(b) }
        assertEquals(listOf(a.stop(),b.stop()),rows)
        assertEquals(listOf(0), scan(a))
        assertEquals(listOf(0,1), scan(a,b))
        assertEquals(listOf(a.stop(),b.stop()),rows)
    }

    @Test fun similarNamesRemainUnconfirmedAndDoNotDonateFields() {
        repeat(2) { scan(a) }
        for (miss in listOf("Vzorx","Vozr","Vznr")) {
            repeat(3) { assertNull(scan(a.copy(lastName=miss,bags=8,floor="8")).single()) }
        }
        assertEquals(listOf(a.stop()),rows)
    }

    @Test fun oneNameReadPlusAnAnonymousFrameDoesNotConfirmAnotherPerson() {
        repeat(2) { scan(a) }
        scan(b.copy(firstName="",lastName=""))
        assertNull(scan(b).single())
        assertEquals(listOf(a.stop()),rows)
    }

    @Test fun streetAndPostcodeCanBeRestoredOnlyBeforeDeparture() {
        val partial = a.copy(address="Smyšlená 9")
        val town = a.copy(address="Smyšlená 9, Testov")
        repeat(2) { scan(partial) }
        repeat(2) { scan(town) }
        assertEquals(town.address, rows.single().address)
        repeat(2) { scan(a) }
        assertEquals(a.address,rows.single().address)
        assertEquals(listOf(0),scan(partial))
        assertEquals(a.address,rows.single().address)
        val draft = listOf(partial.stop())
        val reconciled = RouteCheck.reconcile(draft,listOf(a.copy(tip=200L)))
        assertEquals(partial.key,reconciled.single().key)
        assertEquals(200L,reconciled.single().tip)
        assertNull(RouteCheck.visibleSlots(reconciled,listOf(b.copy(tip=200L)),true).single())
    }

    @Test fun aClippedAddressBetweenDifferentTownsNeverSelectsOneAtRandom() {
        val pair = listOf(a.stop(),a.copy(address="Smyšlená 9, Testovice 20500").stop())
        val partial = a.copy(address="Smyšlená 9",bags=3)
        assertEquals(pair,RouteCheck.extend(pair,listOf(partial),3))
        assertNull(RouteCheck.visibleSlots(pair,listOf(partial),false).single())
    }
}
