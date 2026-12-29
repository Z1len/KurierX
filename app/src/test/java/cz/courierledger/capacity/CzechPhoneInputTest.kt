package cz.courierledger.capacity

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.*
import org.junit.Test

class CzechPhoneInputTest {
    @Test fun groupingIsDisplayOnlyAtBothBoundaries() {
        val cases = listOf("" to "", "7" to "7", "720" to "720", "7204" to "720 4",
            "720420" to "720 420", "7204201" to "720 420 1", "720420111" to "720 420 111")
        for ((digits, display) in cases) {
            val result = CzechPhoneVisualTransformation.filter(AnnotatedString(digits))
            assertEquals(display, result.text.text)
            assertEquals(display.length, result.offsetMapping.originalToTransformed(digits.length))
            assertEquals(digits.length, result.offsetMapping.transformedToOriginal(display.length))
        }
    }
    @Test fun everyCaretPositionRoundTripsAndStaysMonotonic() {
        for (size in 0..9) {
            val result = CzechPhoneVisualTransformation.filter(AnnotatedString("720420111".take(size)))
            val mapping = result.offsetMapping
            val forward = (0..size).map(mapping::originalToTransformed)
            val reverse = (0..result.text.length).map(mapping::transformedToOriginal)
            assertEquals(forward.sorted(), forward)
            assertEquals(reverse.sorted(), reverse)
            assertTrue(forward.all { it in 0..result.text.length })
            assertTrue(reverse.all { it in 0..size })
            for (position in 0..size) assertEquals(position, mapping.transformedToOriginal(mapping.originalToTransformed(position)))
        }
    }
    @Test fun spacesDoNotOccupyAnEditablePosition() {
        val mapping = CzechPhoneVisualTransformation.filter(AnnotatedString("720420111")).offsetMapping
        assertEquals(3, mapping.transformedToOriginal(3))
        assertEquals(3, mapping.transformedToOriginal(4))
        assertEquals(6, mapping.transformedToOriginal(7))
        assertEquals(6, mapping.transformedToOriginal(8))
        assertEquals(4, mapping.originalToTransformed(3))
        assertEquals(8, mapping.originalToTransformed(6))
    }
    @Test fun typingAndBackspacingKeepsRawDigitsAtEveryStep() {
        var raw = ""
        for (digit in "720420111") {
            raw = phoneInputDigits(raw + digit)
            assertEquals(raw, CzechPhoneVisualTransformation.filter(AnnotatedString(raw)).text.text.replace(" ", ""))
        }
        assertEquals("+420720420111", czechPhone(raw))
        while (raw.isNotEmpty()) {
            raw = phoneInputDigits(raw.dropLast(1))
            assertEquals(raw, CzechPhoneVisualTransformation.filter(AnnotatedString(raw)).text.text.replace(" ", ""))
        }
    }
    @Test fun formattedAndInternationalPastesAreNormalizedOnce() {
        for (input in listOf("720420111", "720 420 111", "+420 720 420 111", "00420 720 420 111", "420720420111")) {
            assertEquals(input, "720420111", phoneInputDigits(input))
        }
        assertEquals("420", phoneInputDigits("420"))
        assertEquals("", phoneInputDigits("+420 "))
        assertEquals("720420111", phoneInputDigits("7204201119"))
        assertEquals("720420111", phoneInputDigits("720-420-111"))
    }
}
