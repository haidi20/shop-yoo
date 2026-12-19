package id.warung.monitor.feature.order.domain

/** Upper bound for a single order line; keeps totals and receipt lines sane. */
const val MAX_QTY = 999

/**
 * Cleans qty typed on the numeric keyboard: digits only, no leading zeros and
 * clamped to [MAX_QTY]. An empty string stays empty so the user can clear the
 * field mid-edit without the item disappearing.
 */
fun sanitizeQtyInput(raw: String): String {
    val digits = raw.filter { it in '0'..'9' }
    if (digits.isEmpty()) return ""
    val trimmed = digits.trimStart('0').ifEmpty { "0" }
    val value = trimmed.toIntOrNull() ?: return MAX_QTY.toString()
    return value.coerceAtMost(MAX_QTY).toString()
}

/**
 * Turns the typed text into the qty to store. Empty or invalid text keeps the
 * previous qty; "0" is a deliberate removal.
 */
fun commitQty(typed: String, previous: Int): Int {
    val value = typed.toIntOrNull() ?: return previous
    return value.coerceIn(0, MAX_QTY)
}
