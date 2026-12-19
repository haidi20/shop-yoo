package id.warung.monitor.feature.order.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Keeps only digits and drops leading zeros, so money state stays a plain
 * number ("0005" -> "5", "000" -> "0") and can be parsed with toLongOrNull.
 */
fun normalizeMoneyDigits(raw: String): String {
    val digits = raw.filter { it in '0'..'9' }
    if (digits.isEmpty()) return ""
    val firstNonZero = digits.indexOfFirst { it != '0' }
    return if (firstNonZero == -1) "0" else digits.substring(firstNonZero)
}

/** Formats raw digits with "." thousands separators: "1234567" -> "1.234.567". */
fun formatMoneyDigits(raw: String): String {
    val digits = normalizeMoneyDigits(raw)
    if (digits.isEmpty()) return ""
    val builder = StringBuilder(digits.length + digits.length / 3)
    val firstGroup = digits.length % 3
    var index = 0
    if (firstGroup > 0) {
        builder.append(digits, 0, firstGroup)
        index = firstGroup
    }
    while (index < digits.length) {
        if (builder.isNotEmpty()) builder.append('.')
        builder.append(digits, index, index + 3)
        index += 3
    }
    return builder.toString()
}

/**
 * Draws the thousands separators while the field keeps raw digits as its
 * value. Cursor movement stays correct through [MoneyOffsetMapping].
 */
class MoneyVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val formatted = formatMoneyDigits(raw)
        return TransformedText(AnnotatedString(formatted), MoneyOffsetMapping(raw, formatted))
    }
}

/**
 * Cursor mapping between raw digits and the formatted text. A separator has no
 * original position, so both sides of a "." map to the same digit boundary;
 * the caret can still be moved and typed over without breaking the format.
 */
internal class MoneyOffsetMapping(raw: String, formatted: String) : OffsetMapping {

    private val rawLength = raw.length
    private val keptDigits: Int
    private val keptDigitRawIndex: IntArray
    private val afterDigitDisplayIndex: IntArray
    private val digitsBeforeRawOffset: IntArray
    private val digitsBeforeDisplayOffset: IntArray

    init {
        val rawDigitIndices = raw.indices.filter { raw[it] in '0'..'9' }
        val totalDigits = rawDigitIndices.size
        val leadingZeros = if (totalDigits == 0) {
            0
        } else {
            var zeros = 0
            while (zeros < totalDigits && raw[rawDigitIndices[zeros]] == '0') zeros++
            if (zeros == totalDigits) totalDigits - 1 else zeros
        }
        keptDigits = totalDigits - leadingZeros
        keptDigitRawIndex = IntArray(keptDigits) { rawDigitIndices[leadingZeros + it] }

        afterDigitDisplayIndex = IntArray(keptDigits + 1)
        var position = 0
        for (kept in 1..keptDigits) {
            position += 1
            afterDigitDisplayIndex[kept] = position
            if (kept < keptDigits && (keptDigits - kept) % 3 == 0) position += 1
        }

        digitsBeforeRawOffset = IntArray(rawLength + 1)
        var rawDigitsSeen = 0
        for (index in 0 until rawLength) {
            digitsBeforeRawOffset[index] = rawDigitsSeen
            if (raw[index] in '0'..'9') rawDigitsSeen += 1
        }
        digitsBeforeRawOffset[rawLength] = rawDigitsSeen

        digitsBeforeDisplayOffset = IntArray(formatted.length + 1)
        var displayDigitsSeen = 0
        for (index in formatted.indices) {
            digitsBeforeDisplayOffset[index] = displayDigitsSeen
            if (formatted[index] in '0'..'9') displayDigitsSeen += 1
        }
        digitsBeforeDisplayOffset[formatted.length] = displayDigitsSeen
    }

    override fun originalToTransformed(offset: Int): Int {
        val safeOffset = offset.coerceIn(0, rawLength)
        val removedLeadingZeros = digitsBeforeRawOffset[rawLength] - keptDigits
        val keptBefore = (digitsBeforeRawOffset[safeOffset] - removedLeadingZeros)
            .coerceIn(0, keptDigits)
        return afterDigitDisplayIndex[keptBefore]
    }

    override fun transformedToOriginal(offset: Int): Int {
        val safeOffset = offset.coerceIn(0, digitsBeforeDisplayOffset.size - 1)
        val digitsBefore = digitsBeforeDisplayOffset[safeOffset]
        return when {
            keptDigits == 0 -> 0
            digitsBefore == 0 -> keptDigitRawIndex[0]
            digitsBefore >= keptDigits -> rawLength
            else -> keptDigitRawIndex[digitsBefore]
        }
    }
}
