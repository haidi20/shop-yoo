package id.warung.monitor.feature.order.data

/**
 * Numbers every receipt renderer draws with.
 *
 * Android (`Paint`) and iOS (`UIFont`) both walk the same [wrapLine] and
 * contact-row helpers, so the sizes live here: a change to the page width or
 * text size must move both platforms at once instead of drifting apart.
 */
internal object ReceiptSpec {
    /** Image pixels per layout unit. */
    const val SCALE = 4f

    /** Widest the receipt may get; long lines wrap before this. */
    const val MAX_WIDTH = 720f

    /** Side margin of the receipt page. */
    const val PADDING = 20f

    /** Body size of the receipt text, in layout units. */
    const val TEXT_SIZE = 13f

    /** Store phone/TikTok row; currently the same as the body text. */
    const val CONTACT_TEXT_SIZE = 13f

    /** Smallest contact size before the row is cut instead of shrunk. */
    const val MIN_CONTACT_TEXT_SIZE = 9f

    /** Smallest blank space kept between TikTok and the store phone. */
    const val CONTACT_GAP = 8f

    /** Baseline spacing between two lines. */
    const val LINE_HEIGHT = 20f

    /** Space above the logo or the first text line. */
    const val TOP_PADDING = 40f

    /** Space under the descent of the last text line. */
    const val BOTTOM_PADDING = 40f

    /** Tallest the logo may be drawn, so the text keeps most of the page. */
    const val MAX_LOGO_HEIGHT = 160f

    /** Space between the logo and the receipt title. */
    const val LOGO_GAP = 12f
}

/** Spaces a product name continuation is indented by, so a wrapped name reads as one item. */
internal const val WRAP_INDENT = "  "

/** Closing line of the receipt, centered like the store name. */
internal const val THANK_YOU = "TERIMA KASIH"

/** True for the single store contact row (`TikTok`/`WA`). */
internal fun isStoreContact(line: String): Boolean =
    line.trimStart().startsWith("TikTok:") || line.trimStart().startsWith("WA:")

/**
 * Right edge available to text, taken from the separator column.
 *
 * The `====`/`----` lines are the visual border of the receipt, so their
 * width is the wall every line is wrapped to; text lines themselves are
 * ignored (a long product name must not widen the wall to fit itself).
 * [maxWidth] caps it at the page, and it is the fallback when no separator
 * is present.
 */
internal fun receiptWall(
    lines: List<String>,
    maxWidth: Float,
    measure: (String) -> Float,
): Float = lines
    .filter { line -> line.isNotEmpty() && line.all { it == '=' || it == '-' } }
    .maxOfOrNull(measure)
    ?.coerceAtMost(maxWidth) ?: maxWidth

/**
 * Image height for [lineCount] text lines drawn with [lineHeight] spacing.
 *
 * The last line only needs its descent under the baseline, so the image ends
 * [BOTTOM_PADDING] below the text instead of reserving whole lines.
 */
internal fun receiptHeight(
    lineCount: Int,
    logoBlock: Float,
    ascent: Float,
    descent: Float,
    lineHeight: Float,
    topPadding: Float = 40f,
    bottomPadding: Float = 40f,
): Int {
    val textBlock = (-ascent) + (lineCount - 1).coerceAtLeast(0) * lineHeight + descent
    return (topPadding + logoBlock + textBlock + bottomPadding).toInt().coerceAtLeast(1)
}

/**
 * Splits [line] into lines that fit [maxWidth] pixels at word boundaries.
 *
 * A qty line (`  2x 30.000          60.000`) is split after the qty so the
 * amounts stay whole on the next line when the rest still fits; any other
 * line wraps word by word, and a single word wider than the page is cut as a
 * last resort. Continuation lines of a product name get [WRAP_INDENT].
 */
internal fun wrapLine(
    line: String,
    maxWidth: Float,
    measure: (String) -> Float,
): List<String> {
    if (line.isEmpty()) return listOf("")
    if (measure(line) <= maxWidth) return listOf(line)
    // No room for even one character: return the line instead of looping
    // forever, since every cut would be forced to length 1.
    if (maxWidth <= 0f) return listOf(line)
    // A qty line is split after the qty so "160.000" moves as a whole to the
    // next line instead of being cut mid-number. When the rest does not fit
    // either, the generic word wrap below keeps the unit price with the qty.
    val qtyMatch = QTY_LINE.find(line)
    val qtySplit = qtyMatch?.let { it.range.last + 2 } ?: -1
    if (qtySplit in 1..line.length &&
        measure(line.take(qtySplit).trimEnd()) <= maxWidth &&
        measure(line.substring(qtySplit).trim()) <= maxWidth
    ) {
        return listOf(line.take(qtySplit).trimEnd(), line.substring(qtySplit).trim())
    }
    val indent = WRAP_INDENT
    val out = mutableListOf<String>()
    var rest = line
    while (measure(rest) > maxWidth) {
        // Wrapping is done on the content without its indent, so a line made
        // only of spaces can never loop without shrinking.
        val prefix = rest.takeWhile { it == ' ' }
        val content = rest.substring(prefix.length)
        val room = maxWidth - measure(prefix)
        var cut = longestPrefixThatFits(content, room, measure).coerceAtLeast(1)
        // Cut at a word boundary unless the whole word already fits.
        if (cut < content.length && content[cut] != ' ') {
            val space = content.lastIndexOf(' ', startIndex = cut - 1)
            if (space > 0) cut = space
        }
        out += prefix + content.take(cut).trimEnd()
        rest = indent + content.drop(cut).trimStart()
    }
    out += rest
    return out
}

/**
 * `2x` at the start of a qty line (after the item indent); the unit price
 * follows after one space.
 */
private val QTY_LINE = Regex("^\\s*\\d+x\\b")

/**
 * True when [lines] at [index] is an item heading: the next line is the qty
 * line of that item (`  2x 30.000`). The receipt prints the product name
 * directly above its qty line.
 */
internal fun isItemHeading(lines: List<String>, index: Int): Boolean =
    index + 1 < lines.size && QTY_LINE.containsMatchIn(lines[index + 1])

/** Length of the longest prefix of [text] that fits [maxWidth]. */
private fun longestPrefixThatFits(
    text: String,
    maxWidth: Float,
    measure: (String) -> Float,
): Int {
    var low = 0
    var high = text.length
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (measure(text.substring(0, mid)) <= maxWidth) low = mid else high = mid - 1
    }
    return low
}

/**
 * Keeps [text] inside [maxWidth] without wrapping it.
 *
 * Used for the store contact row, which must stay on one line: the text is cut
 * at a word boundary (or mid-word as a last resort) and an ellipsis marks the
 * cut, so TikTok or the store phone can never cross the right wall.
 */
internal fun shrinkToFit(
    text: String,
    maxWidth: Float,
    measure: (String) -> Float,
): String {
    if (text.isEmpty() || measure(text) <= maxWidth) return text
    val ellipsis = "..."
    val room = maxWidth - measure(ellipsis)
    if (room <= 0f) return ""
    var cut = longestPrefixThatFits(text, room, measure)
    if (cut < text.length && cut > 0 && text[cut] != ' ') {
        val space = text.lastIndexOf(' ', startIndex = cut - 1)
        if (space > 0) cut = space
    }
    // Never drop the entire payload behind a label: `WA: ...` with
    // every digit gone would hide the phone. When the word boundary lands
    // right after the colon, keep one character of the value instead, but
    // only if it still fits.
    if (cut > 0 && text.take(cut).trimEnd().endsWith(":")) {
        var next = cut
        while (next < text.length && text[next] == ' ') next++
        if (next < text.length && measure(text.take(next + 1) + ellipsis) <= maxWidth) {
            cut = next + 1
        }
    }
    return text.take(cut).trimEnd() + ellipsis
}

/** Places TikTok on the left and the store phone next to it without collision. */
internal fun storeContactColumns(
    tiktok: String,
    phone: String,
    wall: Float,
    gap: Float,
    measure: (String) -> Float,
): Pair<String, String> {
    val left = tiktok
    val phoneRoom = if (left.isEmpty()) {
        wall
    } else {
        (wall - measure(left) - gap).coerceAtLeast(0f)
    }
    val right = shrinkToFit(phone, maxWidth = phoneRoom, measure = measure)
    return left to right
}

/** Text size for the store contact row, shrinking only when the pair is too wide. */
internal fun contactTextSize(
    tiktok: String,
    phone: String,
    wall: Float,
    gap: Float,
    measure: (String) -> Float,
    base: Float,
    min: Float,
): Float {
    val textWidth = measure(tiktok) + measure(phone)
    if (textWidth <= 0f) return base
    val available = wall - (if (tiktok.isEmpty() || phone.isEmpty()) 0f else gap)
    if (textWidth <= available || available <= 0f) return base
    // A 5% slack absorbs rounding of the measured glyph advances.
    val fit = base * available / textWidth * 0.95f
    return fit.coerceIn(min, base)
}

/** x of the right-aligned phone column, capped at the page and separator wall. */
internal fun storeContactX(
    left: String,
    right: String,
    wall: Float,
    gap: Float,
    padding: Float,
    pageWidth: Int,
    measure: (String) -> Float,
): Float {
    val rightEdge = minOf(padding + wall, pageWidth - padding)
    val x = rightEdge - measure(right)
    val minX = if (left.isEmpty()) padding else padding + measure(left) + gap
    return x.coerceAtLeast(minX)
}

/** Splits a store contact row into its TikTok column and its phone column. */
internal fun splitContactRow(line: String): Pair<String, String> {
    val phoneAt = line.indexOf("WA:")
    return if (phoneAt < 0) {
        line.trim() to ""
    } else {
        line.take(phoneAt).trim() to line.substring(phoneAt)
    }
}
