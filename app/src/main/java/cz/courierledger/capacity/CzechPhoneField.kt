package cz.courierledger.capacity

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/** Keep editable text and IME selection in digit coordinates; grouping is display only. */
internal object CzechPhoneVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val size = text.length
        val grouped = text.text.chunked(3).joinToString(" ")
        val separators = ((size - 1).coerceAtLeast(0) / 3)
        return TransformedText(AnnotatedString(grouped), object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                val position = offset.coerceIn(0, size)
                return position + minOf(position / 3, separators)
            }
            override fun transformedToOriginal(offset: Int): Int {
                val position = offset.coerceIn(0, grouped.length)
                // A grouping space and the following digit boundary map to the same caret.
                val spaces = minOf(position / 4, separators)
                return (position - spaces).coerceIn(0, size)
            }
        })
    }
}

@Composable
internal fun CzechPhoneField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Телефон · 9 цифр"
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(phoneInputDigits(it)) },
        visualTransformation = CzechPhoneVisualTransformation,
        prefix = { Text("+420 ") },
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
    )
}
