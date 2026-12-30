package id.warung.monitor.feature.order.domain

const val MAX_QTY_MILLI: Long = 999_999_000L

val canonicalPurchaseUnits: List<String> = listOf(
    "pcs",
    "kg",
    "gram",
    "liter",
    "dus",
    "bungkus",
    "pack",
    "ikat",
)

private val CANONICAL_UNIT_SET: Set<String> = canonicalPurchaseUnits.toSet()

/**
 * Keeps digits and at most one decimal separator, with no more than three
 * fractional digits. A dot is treated as a comma for typing convenience.
 */
fun sanitizeQtyDecimal(raw: String): String {
    val digitsAndSeparators = raw.map { char ->
        when {
            char in '0'..'9' -> char
            char == '.' || char == ',' -> ','
            else -> null
        }
    }.filterNotNull()
    if (digitsAndSeparators.none { it in '0'..'9' }) return ""

    val firstSeparator = digitsAndSeparators.indexOf(',').takeIf { it >= 0 }
    val wholeRaw = if (firstSeparator == null) {
        digitsAndSeparators.joinToString("")
    } else {
        digitsAndSeparators.take(firstSeparator).joinToString("")
    }
    val wholeDigits = wholeRaw.dropWhile { it == '0' }.ifEmpty { "0" }
    if (firstSeparator == null) return wholeDigits

    val fractional = digitsAndSeparators
        .drop(firstSeparator + 1)
        .filter { it in '0'..'9' }
        .take(3)
        .joinToString("")
    return if (fractional.isEmpty()) "$wholeDigits," else "$wholeDigits,$fractional"
}

/** Parses the typed decimal into thousandths; `null` means invalid or too large. */
fun qtyToMilli(text: String): Long? {
    val sanitized = sanitizeQtyDecimal(text).trimEnd(',')
    if (sanitized.isEmpty()) return null
    val parts = sanitized.split(',', limit = 2)
    val whole = parts[0].toLongOrNull() ?: return null
    val fractionalRaw = parts.getOrNull(1).orEmpty()
    val fractional = fractionalRaw.padEnd(3, '0').take(3).toLongOrNull() ?: return null
    if (whole > MAX_QTY_MILLI / 1000) return null
    val milli = whole * 1000 + fractional
    return milli.takeIf { it in 0..MAX_QTY_MILLI }
}

fun formatQtyMilli(milli: Long): String {
    val safe = milli.coerceAtLeast(0L)
    val whole = safe / 1000
    val fraction = (safe % 1000).toString().padStart(3, '0').trimEnd('0')
    return if (fraction.isEmpty()) whole.toString() else "$whole,$fraction"
}

/** Half-up rupiah rounding without floating point arithmetic. */
fun purchaseSubtotal(qtyMilli: Long, unitPrice: Long): Long {
    if (qtyMilli < 0L || unitPrice < 0L) return 0L
    val whole = qtyMilli / 1000
    val remainder = qtyMilli % 1000
    if (whole > 0L && unitPrice > (Long.MAX_VALUE - 500L) / whole) return Long.MAX_VALUE
    val wholePart = whole * unitPrice
    val fractionPart = if (remainder == 0L) {
        0L
    } else {
        if (unitPrice > (Long.MAX_VALUE - 500L) / remainder) return Long.MAX_VALUE
        (remainder * unitPrice + 500L) / 1000L
    }
    if (wholePart > Long.MAX_VALUE - fractionPart) return Long.MAX_VALUE
    return wholePart + fractionPart
}

/** Adds two non-negative rupiah amounts without wrapping past [Long.MAX_VALUE]. */
fun saturatingAdd(left: Long, right: Long): Long =
    if (right > Long.MAX_VALUE - left) Long.MAX_VALUE else left + right

/** Subtracts a non-negative rupiah amount and clamps the result at zero. */
fun saturatingSub(left: Long, right: Long): Long =
    if (right <= 0L) left else if (left <= right) 0L else left - right

/** Multiplies two non-negative rupiah factors without wrapping past [Long.MAX_VALUE]. */
fun saturatingMultiply(left: Long, right: Long): Long {
    if (left <= 0L || right <= 0L) return 0L
    return if (left > Long.MAX_VALUE / right) Long.MAX_VALUE else left * right
}

fun isCanonicalPurchaseUnit(unit: String): Boolean = unit in CANONICAL_UNIT_SET

/**
 * Stable grouping key for free-text suppliers, so spacing, punctuation, and
 * letter case never split one supplier into several price histories.
 */
fun normalizeSupplierKey(raw: String): String {
    val builder = StringBuilder()
    var pendingSeparator = false
    for (char in raw.trim().lowercase()) {
        if (char.isLetterOrDigit()) {
            if (pendingSeparator && builder.isNotEmpty()) builder.append('-')
            builder.append(char)
            pendingSeparator = false
        } else {
            pendingSeparator = true
        }
    }
    return builder.toString()
}

fun moneyDigitsToLong(raw: String): Long =
    raw.filter { it in '0'..'9' }.trimStart('0').ifEmpty { "0" }.toLongOrNull() ?: 0L

/** Keeps only digits and drops leading zeros so money state stays canonical. */
fun normalizeMoneyDigits(raw: String): String {
    val digits = raw.filter { it in '0'..'9' }
    if (digits.isEmpty()) return ""
    val firstNonZero = digits.indexOfFirst { it != '0' }
    return if (firstNonZero == -1) "0" else digits.substring(firstNonZero)
}
