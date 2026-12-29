package cz.courierledger.trips

import org.junit.Assert.*
import org.junit.Test

class ScanVotesTest {
    private val complete=Card("Modelová 24/18, Testov 10000",6,
        firstName="Eva",lastName="Vzorová",suggestedTip=0L)

    @Test fun repeatedAnonymousAddressFragmentNeverBecomesAnExtraOrder() {
        val votes=ScanVotes()
        val fragment=Card("ová 18, Testov 10000",6)
        var rows=emptyList<Stop>()
        repeat(5) {
            rows=RouteCheck.extend(rows,votes.cards(listOf(fragment),false),12)
            assertTrue("An anonymous fragment without a tip is still only evidence",rows.isEmpty())
        }
        repeat(2) { rows=RouteCheck.extend(rows,votes.cards(listOf(complete),false),12) }
        assertEquals(listOf(complete.stop()),rows)
    }

    @Test fun heldObservationsCanSupplyBagsAsSoonAsTheNameAppears() {
        val votes=ScanVotes()
        val anonymous=complete.copy(firstName="",lastName="",suggestedTip=null)
        repeat(2) { assertTrue(votes.cards(listOf(anonymous),false).isEmpty()) }
        val nameOnly=complete.copy(bags=UNKNOWN_BAGS,suggestedTip=null)
        assertEquals(complete.copy(suggestedTip=null),votes.cards(listOf(nameOnly),false).single())
    }

    @Test fun explicitZeroTipConfirmsAnAnonymousOrderAndHistoryIsUnchanged() {
        val anonymous=complete.copy(firstName="",lastName="")
        val listVotes=ScanVotes()
        assertTrue(listVotes.cards(listOf(anonymous),false).isEmpty())
        assertEquals(anonymous,listVotes.cards(listOf(anonymous),false).single())
        val history=anonymous.copy(tip=0L,suggestedTip=null,timed=true)
        val historyVotes=ScanVotes()
        assertTrue(historyVotes.cards(listOf(history),true).isEmpty())
        val accepted=historyVotes.cards(listOf(history),true)
        assertEquals(history,accepted.single())
        assertEquals(0L,collectDay(emptyList(),accepted).single().tip)
    }

    @Test fun aTipConflictCannotSupplyTheMissingIdentityOfAnAnonymousOrder() {
        val votes=ScanVotes()
        val zero=complete.copy(firstName="",lastName="")
        val paid=zero.copy(suggestedTip=1000L)
        assertTrue(votes.cards(listOf(zero),false).isEmpty())
        assertTrue(votes.cards(listOf(paid),false).isEmpty())
        assertEquals(paid,votes.cards(listOf(paid),false).single())
    }

    @Test fun anonymousObservationMayFillOnlyOneExactExistingAddress() {
        val anonymous=complete.copy(firstName="",lastName="",suggestedTip=null)
        val saved=complete.stop().copy(bags=UNKNOWN_BAGS,suggestedTip=null)
        val votes=ScanVotes()
        assertTrue(votes.cards(listOf(anonymous),false,existing=listOf(saved)).isEmpty())
        val accepted=votes.cards(listOf(anonymous),false,existing=listOf(saved))
        assertEquals(anonymous,accepted.single())
        assertEquals(complete.bags,RouteCheck.extend(listOf(saved),accepted,12).single().bags)

        for (existing in listOf(
            listOf(saved.copy(address="Modelová 99/18, Testov 10000")),
            listOf(saved.copy(address="Modelová 24/18")),
            listOf(saved,saved.copy(firstName="Jan",lastName="Zkušební")),
            listOf(saved.copy(bags=7))
        )) {
            val other=ScanVotes()
            repeat(3) { assertTrue(other.cards(listOf(anonymous),false,existing=existing).isEmpty()) }
        }
    }

    @Test fun existingAddressDoesNotTurnConflictingAmountsIntoAnAnonymousMatch() {
        val zero=complete.copy(firstName="",lastName="")
        val paid=zero.copy(suggestedTip=1000L)
        val votes=ScanVotes()
        val saved=listOf(complete.stop())
        assertTrue(votes.cards(listOf(zero),false,existing=saved).isEmpty())
        assertTrue(votes.cards(listOf(paid),false,existing=saved).isEmpty())
    }
}
