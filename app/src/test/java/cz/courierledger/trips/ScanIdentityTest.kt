package cz.courierledger.trips

import cz.courierledger.ocr.OcrLine
import org.junit.Assert.*
import org.junit.Test

class ScanIdentityTest {
    private val a = Card("Smyšlená 123/4, Testov 10000", 6, firstName="Eva", lastName="Vzorová", suggestedTip=2000L)
    private val typo = a.copy(firstName="Eya",lastName="Vzorova")
    private fun box(c: Card,y: Int=200) = LocatedCard(c,OcrLine(c.address,100,y,900,y+250,.95f))

    @Test fun readableFieldsConfirmAfterTwoFramesDespiteDifferentNames() {
        val capture = ListCapture()
        var rows = capture.read(emptyList(),listOf(box(a)),20,1080,1920).rows
        assertTrue(rows.isEmpty())
        rows = capture.read(rows,listOf(box(typo)),20,1080,1920).rows
        assertEquals(1,rows.size)
        repeat(30) { i ->
            val read = capture.read(rows,listOf(box(if(i%2==0) a else typo)),20,1080,1920)
            rows=read.rows
            assertEquals(1,rows.size)
            assertEquals(0,read.slots.single())
            assertTrue(read.uncertain.isEmpty())
        }
        assertEquals(6,rows.single().bags)
        assertEquals(2000L,rows.single().suggestedTip)
    }

    @Test fun identicalFingerprintIsOneOrderEvenWhenTwoRowsAreVisible() {
        val capture=ListCapture()
        var rows=emptyList<Stop>()
        repeat(4) { rows=capture.read(rows,listOf(box(a),box(typo,700)),20,1080,1920).rows }
        assertEquals(1,rows.size)
    }

    @Test fun nullTipAndUnknownBagsAreNeverZeroFingerprints() {
        assertNull(a.copy(suggestedTip=null).scanIdentity())
        assertNull(a.copy(bags=UNKNOWN_BAGS).scanIdentity())
        assertNotNull(a.copy(bags=0,suggestedTip=0L).scanIdentity())
        assertFalse(sameScan(a,a.copy(bags=7)))
        assertFalse(sameScan(a,a.copy(suggestedTip=3000L)))
        assertFalse(sameScan(a,a.copy(address="Smyšlená 124/4, Testov 10000")))
        assertFalse(sameScan(a,a.copy(address="Smyšlená 123/4, Vzorkov 20000")))
    }

    @Test fun sameHouseWithDifferentTipsOrBagsKeepsSeparateDeliveries() {
        for (b in listOf(typo.copy(bags=7),typo.copy(suggestedTip=3000L))) {
            val capture=ListCapture()
            var rows=emptyList<Stop>()
            repeat(4) { rows=capture.read(rows,listOf(box(a),box(b,700)),20,1080,1920).rows }
            assertEquals(2,rows.size)
        }
    }

    @Test fun historyAcceptsAUniqueAddressAndBagsWithoutAnExactName() {
        val planned=listOf(a.stop())
        val first=a.copy(tip=2000L,suggestedTip=null,timed=true)
        val second=typo.copy(tip=2000L,suggestedTip=null,timed=true)
        val votes=ScanVotes()
        assertTrue(votes.cards(listOf(first),true).isEmpty())
        val voted=votes.cards(listOf(second),true)
        val result=RouteCheck.reconcile(planned,voted)
        assertEquals(2000L,result.single().tip)
        assertEquals(a.fullName,result.single().fullName)
        assertEquals(listOf(0),RouteCheck.visibleSlots(result,listOf(second),true))
        val ambiguous=planned+typo.stop()
        assertEquals(ambiguous,RouteCheck.reconcile(ambiguous,listOf(second.copy(firstName="Jiná",lastName="Osoba"))))
    }

    @Test fun differentAmountsCannotVoteEachOtherIntoHistory() {
        val votes=ScanVotes()
        assertTrue(votes.cards(listOf(a.copy(tip=2000L)),true).isEmpty())
        assertTrue(votes.cards(listOf(typo.copy(tip=3000L)),true).isEmpty())
    }

    @Test fun wholeDayVotingPreservesSeparateCompletionTimes() {
        val early=a.copy(tip=2000L,suggestedTip=null,timed=true,completedMinute=600)
        val late=early.copy(completedMinute=900)
        val votes=ScanVotes()
        assertTrue(votes.cards(listOf(early,late),true).isEmpty())
        assertEquals(listOf(600,900),votes.cards(listOf(early,late),true).map { it.completedMinute })
        val changed=ScanVotes()
        changed.cards(listOf(early),true,wholeDay=true)
        assertTrue(changed.cards(listOf(late),true,wholeDay=true).isEmpty())
    }

    @Test fun clockFlickerDoesNotBlockTheTipOnAKnownRun() {
        val first=a.copy(tip=2000L,suggestedTip=null,timed=true,completedMinute=600)
        val second=typo.copy(tip=2000L,suggestedTip=null,timed=true,completedMinute=608)
        val votes=ScanVotes()
        assertTrue(votes.cards(listOf(first),true).isEmpty())
        val checked=RouteCheck.reconcile(listOf(a.stop()),votes.cards(listOf(second),true))
        assertEquals(2000L,checked.single().tip)
    }

    @Test fun dailyOverlapIgnoresNameButPreservesSeparateRunsAndManualCorrections() {
        val first=a.copy(tip=2000L,suggestedTip=null,completedMinute=600)
        val second=typo.copy(tip=2000L,suggestedTip=null,completedMinute=600)
        val rows=collectDay(emptyList(),listOf(first))
        assertEquals(rows,collectDay(rows,listOf(second)))
        assertEquals(2,collectDay(rows,listOf(second.copy(completedMinute=900))).size)
        val manual=rows.map { it.copy(addressEdited=true) }
        assertEquals(manual,collectDay(manual,listOf(second)))
    }

    @Test fun dailyNameRestorationRequiresTwoFramesOfTheSameRun() {
        val clear = a.copy(tip = 2000L, suggestedTip = null, timed = true, completedMinute = 600)
        val clipped = clear.copy(firstName = clear.lastName, lastName = "")
        val late = clipped.copy(completedMinute = 900)
        val votes = ScanVotes()
        var saved = emptyList<Stop>()
        repeat(2) { saved = votes.collectDay(saved, listOf(clipped, late)) }
        assertEquals(listOf(clipped.fullName, clipped.fullName), saved.map { it.fullName })
        saved = votes.collectDay(saved, listOf(clear, clear))
        saved = votes.collectDay(saved, listOf(clear.copy(completedMinute = 900)))
        assertEquals(listOf(clipped.fullName, clipped.fullName), saved.map { it.fullName })
        saved = votes.collectDay(saved, listOf(clear))
        assertEquals(listOf(clear.fullName, clipped.fullName), saved.map { it.fullName })
        assertEquals(listOf(600, 900), saved.map { it.completionMinute() })
    }

    @Test fun dailyRestorationNeverRenamesAnExistingOrEditedRow() {
        val clear = a.copy(tip = 2000L, suggestedTip = null, timed = true, completedMinute = 600)
        val clipped = clear.copy(firstName = clear.lastName, lastName = "")
        val saved = collectDay(emptyList(), listOf(clipped)).single()
        for (row in listOf(saved, saved.copy(addressEdited = true), saved.copy(cargo = "DEMO"))) {
            val votes = ScanVotes()
            var result = listOf(row)
            repeat(4) { result = votes.collectDay(result, listOf(clear)) }
            assertEquals(listOf(row), result)
        }
    }

    @Test fun aMissingPreviewDoesNotResetStableAddressAndBagsForAnRnMError() {
        val first=a.copy(firstName="Eva",lastName="Normova")
        val second=first.copy(lastName="Nomova",suggestedTip=null)
        val votes=ScanVotes()
        assertTrue(votes.cards(listOf(first),false).isEmpty())
        val accepted=votes.cards(listOf(second),false).single()
        assertEquals(first.bags,accepted.bags)
        assertEquals(first.fullName,accepted.fullName)
        assertEquals(first.suggestedTip,accepted.suggestedTip)
    }

    @Test fun twoIndependentRnReadingsCanRepairAnEarlierMName() {
        val misread=a.copy(lastName="Nomová")
        val clear=a.copy(lastName="Nornová")
        val capture=ListCapture()
        var rows=emptyList<Stop>()
        repeat(2) { rows=capture.read(rows,listOf(box(misread)),20,1080,1920).rows }
        assertEquals(misread.fullName,rows.single().fullName)
        rows=capture.read(rows,listOf(box(clear)),20,1080,1920).rows
        assertEquals(misread.fullName,rows.single().fullName)
        rows=capture.read(rows,listOf(box(clear)),20,1080,1920).rows
        assertEquals(clear.fullName,rows.single().fullName)
        assertEquals(a.bags,rows.single().bags)
        assertEquals(a.suggestedTip,rows.single().suggestedTip)
        repeat(6) { rows=capture.read(rows,listOf(box(misread)),20,1080,1920).rows }
        assertEquals(clear.fullName,rows.single().fullName)
        assertEquals(1,rows.size)
    }

    @Test fun rnRepairDoesNotOverwriteAPreexistingManualName() {
        val manual=a.copy(lastName="Nomová").stop()
        val clear=a.copy(lastName="Nornová")
        for (row in listOf(manual,manual.copy(addressEdited=true))) {
            val capture=ListCapture()
            var rows=listOf(row)
            // Even two matching camera reads must not turn a loaded/manual
            // recipient into an editable capture-created name.
            repeat(2) { rows=capture.read(rows,listOf(box(a.copy(lastName="Nomová"))),20,1080,1920).rows }
            repeat(8) { rows=capture.read(rows,listOf(box(clear)),20,1080,1920).rows }
            assertEquals(listOf(row),rows)
        }
    }

    @Test fun aLongerDifferentNameIsNotACosmeticRnRepair() {
        val capture=ListCapture()
        var rows=emptyList<Stop>()
        repeat(2) { rows=capture.read(rows,listOf(box(a)),20,1080,1920).rows }
        val other=a.copy(firstName="Jana",lastName="Modelová")
        repeat(8) { rows=capture.read(rows,listOf(box(other)),20,1080,1920).rows }
        assertEquals(listOf(a.stop()),rows)
    }

}
