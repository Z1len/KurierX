package cz.courierledger.training

import org.junit.Assert.*
import org.junit.Test

class TrainingChangesTest {
    private val form = SessionForm("Jan Novák","Anna Model","2026-12-10","Liboc","REG","05:15","3")
    private val original = Session("s",form,123L,7,List(20) { "a" },14,456L,pending=false)

    @Test fun correctionAndRemovalRequireRealReasons() {
        for (next in listOf(null,form.copy(rounds="5"))) {
            for (reason in listOf("", "   ", " \n\t ", "...", "a".repeat(501))) {
                assertThrows(IllegalArgumentException::class.java) { original.changeTo(next,reason) }
            }
            assertThrows(IllegalArgumentException::class.java) { original.copy(pending=true).changeTo(next,"Ошибка") }
        }
        assertThrows(IllegalArgumentException::class.java) { original.changeTo(form,"Ошибка") }
    }

    @Test fun completedLessonCanBeCorrectedWithoutChangingExamOrPrivateAnswers() {
        val updated = original.changeTo(form.copy(rounds="5",date="2026-12-11"),"Ещё два кольца")
        assertEquals(1L,updated.rev)
        assertEquals(original.copy(form=updated.form,rev=1L),updated)
        val removed = updated.changeTo(null,"Дубликат")
        assertEquals(updated.copy(rev=2L),removed)
    }

    @Test fun staleEditsNeverOverwriteOwnerData() {
        val moved = original.copy(form=form.copy(trainerName="Eva Model"),rev=2L,score=0,answers=List(20){""})
        assertEquals(moved,original.progressFor(moved))
        val reset = moved.copy(variant=null,score=null,finishedAt=null)
        assertEquals(reset,original.progressFor(reset))
        assertEquals(moved.form,original.acceptRemote(moved).form)
    }

    @Test fun syncedCorrectionsDoNotDestroyLocalProgress() {
        val current = original.copy(score=null,finishedAt=null)
        val remote = current.copy(form=form.copy(rounds="5"),rev=3,answers=List(20){""})
        assertEquals(current.answers,current.acceptRemote(remote).answers)
        val merged = original.copy(pending=true).progressFor(remote)
        assertEquals(remote.form,merged.form)
        assertEquals(remote.rev,merged.rev)
        assertEquals(14,merged.score)
        assertTrue(merged.pending)
        assertTrue(merged.uploaded)
    }

    @Test fun newRecordsAreDistinguishedFromPreviouslySyncedOnes() {
        assertFalse(Session("new",form).uploaded)
        assertTrue(original.uploaded)
        assertTrue(original.copy(pending=true).uploaded)
        assertFalse(original.copy(pending=true).progressFor(original).pending)
    }
}
