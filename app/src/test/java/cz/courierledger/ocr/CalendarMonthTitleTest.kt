package cz.courierledger.ocr

import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarMonthTitleTest {
    private fun parse(title: String, positioned: Boolean): YearMonth? {
        val lines = if (positioned) listOf(OcrLine(title, 0, 0, 300, 30, null)) else emptyList()
        return CalendarOcrParser.parse(OcrText(title, 1.0, lines)).month
    }

    @Test fun juneAndJulyRemainDistinctWithAndWithoutPositionedLines() {
        for (positioned in listOf(true, false)) {
            assertEquals(YearMonth.of(2026, 6), parse("Červen 2026", positioned))
            assertEquals(YearMonth.of(2026, 7), parse("« Červenec 2026 »", positioned))
            assertEquals(YearMonth.of(2026, 7), parse("CERVENEC 2026", positioned))
        }
    }

    @Test fun monthEmbeddedInAnotherWordDoesNotChooseAMonthToReplace() {
        for (positioned in listOf(true, false)) {
            assertNull(parse("ČervenecX 2026", positioned))
            assertNull(parse("Xčerven 2026", positioned))
        }
    }
}
