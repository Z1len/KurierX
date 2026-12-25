package cz.courierledger.training

import org.junit.Assert.*
import org.junit.Test

class CzechExamTest {
    private val form = SessionForm("Jan Vzorový", "Eva Testová", "2026-10-12","Praha – Liboc", "OT","07:30","2")

    @Test fun hundredDifferentReproducibleTests() {
        val uniqueSets = mutableSetOf<Set<String>>()
        val positions = mutableSetOf<Int>()
        for (id in 1..100) {
            val quiz = CzechExam.variant(id)
            assertEquals(quiz,CzechExam.variant(id))
            assertEquals(20,quiz.map { it.prompt }.distinct().size)
            assertTrue(uniqueSets.add(quiz.map { it.prompt }.toSet()))
            assertEquals(List(10){Level.EASY}+List(7){Level.MEDIUM}+List(3){Level.OPEN},quiz.map { it.level })
            quiz.take(17).forEach {
                assertEquals(3,it.choices.toSet().size)
                assertEquals(1,it.choices.count(it::correct))
                positions.add(it.choices.indexOf(it.example))
            }
            quiz.takeLast(3).forEach {
                assertTrue(it.choices.isEmpty())
                assertFalse(it.correct(" "))
                assertFalse(it.correct("to nevim"))
                assertFalse(it.correct("ne "+it.example))
                assertTrue(it.prompt,it.correct(it.example))
            }
            assertEquals(20,CzechExam.score(quiz,quiz.map { it.example }))
            assertEquals(0,CzechExam.score(quiz,List(20) { "nevím" }))
        }
        assertEquals(setOf(0,1,2),positions)
        assertThrows(IllegalArgumentException::class.java) { CzechExam.variant(0) }
        assertThrows(IllegalArgumentException::class.java) { CzechExam.variant(101) }
    }

    @Test fun shortAnswersAllowDifferentFormsAndRejectContradictions() {
        val bank=(1..100).flatMap { CzechExam.variant(it) }.filter { it.level==Level.OPEN }.associateBy { it.example }
        fun check(example:String, accepted:List<String>, rejected:List<String>) {
            val q=bank.getValue(example)
            accepted.forEach { assertTrue(it,q.correct(it)) }
            rejected.forEach { assertFalse(it,q.correct(it)) }
        }
        check("Ve třetím patře",listOf("ve tretim patre", "3.", "TŘETÍ patro!","3 patro"),
            listOf("13. patro","v druhém patře","3 nebo 4"))
        check("U výtahu",listOf("U VYTAHU!","Budu čekat u výtahu.", "u vytah"),listOf("U dveří","ne u výtahu"))
        check("9:50",listOf("9.50","v 09:50", "0950"),listOf("19:50","9:05","9:50 nebo 10:50"))
        check("30 Kč",listOf("Třicet korun.", "30Kc", "Vrátím mu 30 Kč."),listOf("-40 Kč","130","30 nebo 40"))
        check("Omlouvám se",listOf("Promiňte!","Omlouvam se za zpozdeni.", "Je mi to lito"),listOf("To nevadí.","Neomlouvám se"))
        check("Zavolám",listOf("ZAVOLAM", "Zavolat zákazníkovi."),listOf("Nezavolám","Zazvoním"))
    }

    @Test fun oneAttemptKeepsTheVariantAndCannotBeChangedAfterSubmission() {
        val initial=Session("sample",form)
        assertNull(initial.variant)
        assertThrows(IllegalArgumentException::class.java) { initial.answer(0,"answer") }
        val started=initial.begin()
        assertTrue(requireNotNull(started.variant) in 1..100)
        assertSame(started,started.begin())
        val questions=CzechExam.variant(requireNotNull(started.variant))
        var draft=started
        for (i in 0..18) draft=draft.answer(i,questions[i].example)
        assertEquals(19,draft.progress)
        assertThrows(IllegalArgumentException::class.java) { draft.submit() }
        val completed=draft.answer(19,"nevím").submit()
        assertEquals(19,completed.score)
        assertNotNull(completed.finishedAt)
        assertThrows(IllegalArgumentException::class.java) { completed.begin() }
        assertThrows(IllegalArgumentException::class.java) { completed.answer(19,"A") }
        assertThrows(IllegalArgumentException::class.java) { completed.submit() }
    }

    @Test fun completeTrainingDataIsRequiredBeforeStarting() {
        assertNull(form.error())
        assertNull(form.copy(cycle="REG",rounds="0").error())
        assertEquals("Jan Novák",form.copy(trainerName="  Jan   Novák ").trimmed().trainerName)
        listOf(form.copy(trainerName="Jan"),form.copy(studentName=""),form.copy(studentName="Jan 23"),
            form.copy(date="2026-02-31"),form.copy(start="24:01"),form.copy(warehouse=""),
            form.copy(rounds=""),form.copy(rounds="-1"),form.copy(cycle="EXPRESS")).forEach { invalid ->
            assertNotNull(invalid.error())
            assertThrows(IllegalArgumentException::class.java) { Session("sample",invalid).begin() }
        }
    }

    @Test fun onlyWebLinksAreAccepted() {
        assertTrue(LearningLinks().valid())
        assertTrue(LearningLinks("https://forms.gle/abc","https://docs.google.com/document/d/123").valid())
        assertFalse(LearningLinks("http://example.org").valid())
        assertFalse(LearningLinks(guideUrl="javascript:void(0)").valid())
        assertFalse(LearningLinks("https://docs.google.com@elsewhere.test").valid())
        assertFalse(LearningLinks(notes=".".repeat(2001)).valid())
    }
}
