package id.warung.monitor.feature.order.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.core.content.FileProvider
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.buildOrderText
import java.io.File
import java.io.FileOutputStream

/**
 * Spaces a product name continuation is indented by, so a wrapped name reads
 * as one item instead of a new product.
 */
private const val WRAP_INDENT = "  "

/** Closing line of the receipt, centered like the store name. */
private const val THANK_YOU = "TERIMA KASIH"

/**
 * Renders the receipt text to a PNG in the app cache and returns a
 * shareable `FileProvider` URI.
 *
 * The image is light on purpose (thermal receipt look) even when the app runs
 * in dark mode, so the customer receives a readable invoice in WhatsApp.
 */
class ReceiptRenderer(private val context: Context) {

    fun render(state: CreateOrderUiState, store: StoreSettings = StoreSettings()): Uri? = try {
        val bitmap = renderBitmap(state, store)
        val dir = File(context.cacheDir, "invoices").apply { mkdirs() }
        val file = File(dir, "invoice_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        bitmap.recycle()
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } catch (_: Exception) {
        null
    }

    /** Draws the receipt text on a light bitmap; used by [render] and tests. */
    internal fun renderBitmap(
        state: CreateOrderUiState,
        store: StoreSettings = StoreSettings(),
    ): Bitmap {
        // Every length in this function is a layout pixel; drawing happens at
        // RECEIPT_SCALE times that. WhatsApp stretches a small image to the
        // chat width, so a 320 px receipt was upscaled ~3x and the glyphs
        // looked broken. A larger PNG keeps the same proportions and is
        // downscaled instead.
        val scale = RECEIPT_SCALE
        // Thin side margin: the receipt is shared as a photo, so a wide
        // white band around the text only made the content look smaller.
        val padding = 20f * scale
        // 20 px spacing for the 13 px monospace text: still airy enough to
        // read a wrapped product name as separate lines, without the gaps of
        // the old 25/38 pairing.
        val lineHeight = 20f * scale
        // buildOrderText ends every line with a newline, so lines() adds one
        // empty line at the end; keeping it would draw a blank line and grow
        // the image by a full lineHeight for nothing.
        val lines = buildOrderText(state, store).replace("*", "").lines()
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isEmpty() }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#1A1A1A")
            // The receipt is shared as a photo that WhatsApp scales to the
            // chat width, so the body matches the store contact row (13 px):
            // anything larger looked oversized next to it in WhatsApp.
            textSize = RECEIPT_TEXT_SIZE * scale
            typeface = Typeface.MONOSPACE
        }
        // The separator lines define the receipt column, and text never
        // crosses their right end: a long product name wraps to the next line
        // instead of running past the "wall" and making the photo asymmetric.
        val measure: (String) -> Float = { text -> paint.measureText(text) }
        // The store contact row is drawn smaller than the body, so its width
        // must be measured at its own size; measuring it at 13 px would widen
        // the page past the wall and leave a white band on the right.
        val measureAt: (String, Float) -> Float = { text, size ->
            val saved = paint.textSize
            paint.textSize = size
            val result = paint.measureText(text)
            paint.textSize = saved
            result
        }
        val wall = receiptWall(lines, MAX_RECEIPT_WIDTH * scale - padding * 2, measure)
        // The store contact row is drawn at the smaller size, so it is never
        // wrapped: splitting it would put TikTok and the store phone on
        // separate lines.
        // A product name is the line right above its qty line, so it is
        // drawn bold; the flag rides along when the name wraps.
        val wrapped = lines.flatMapIndexed { index, line ->
            val isHeading = isItemHeading(lines, index)
            val pieces = if (isStoreContact(line)) listOf(line) else wrapLine(line, wall, measure)
            pieces.map { piece -> piece to isHeading }
        }
        // The store name is the first line and may wrap; every piece of it is
        // centered over the receipt column.
        // Without a store name the first line is already the separator, so
        // there is no title to center or bold.
        val firstLine = lines.firstOrNull().orEmpty()
        val hasTitle = firstLine.isNotEmpty() &&
            firstLine.any { it != '=' && it != '-' } &&
            !isStoreContact(firstLine)
        val titleLineCount = if (hasTitle) wrapLine(firstLine, wall, measure).size else 0
        // The image is exactly the content plus equal padding on both sides,
        // so the receipt is symmetric instead of left-aligned in a fixed
        // 720 px page with a wide empty band on the right.
        val contentWidth = wrapped.maxOfOrNull { (line, _) ->
            if (isStoreContact(line)) {
                // The row is cut to the wall when drawn, so it can never
                // widen the page past the separator column.
                measureAt(line, STORE_CONTACT_TEXT_SIZE * scale).coerceAtMost(wall)
            } else {
                measure(line)
            }
        } ?: 0f
        // No minimum width: forcing the page wider than the content put the
        // extra pixels entirely on the right, so the receipt looked off-center
        // once the font shrank below the old minimum.
        val width = (contentWidth + padding * 2).toInt().coerceAtLeast(1)
        // The logo sits above the title, centered and capped so a square or
        // wide image never pushes the receipt text off the page.
        val logo = if (store.showsLogoOnReceipt) LogoImage.decode(store.logo) else null
        val logoRatio = logo?.let { image ->
            minOf(
                (width - padding * 2) / image.width,
                MAX_LOGO_HEIGHT * scale / image.height,
                1f,
            )
        }
        val logoWidth = logo?.let { (it.width * (logoRatio ?: 1f)).toInt() } ?: 0
        val logoHeight = logo?.let { (it.height * (logoRatio ?: 1f)).toInt() } ?: 0
        // Height follows the drawn text: top padding, the logo block, the
        // first line down to its baseline, the gaps between lines, the
        // descent of the last line and the bottom padding. A fixed reserve
        // would leave a white band under short receipts.
        val metrics = paint.fontMetrics
        val logoBlock = if (logo != null) logoHeight + LOGO_GAP * scale else 0f
        val height = receiptHeight(
            lineCount = wrapped.size,
            logoBlock = logoBlock,
            ascent = metrics.ascent,
            descent = metrics.descent,
            lineHeight = lineHeight,
            topPadding = TOP_PADDING * scale,
            bottomPadding = BOTTOM_PADDING * scale,
        )
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.parseColor("#F8F8F6"))
        var y = TOP_PADDING * scale
        if (logo != null && logoRatio != null) {
            val left = ((width - logoWidth) / 2f)
            canvas.drawBitmap(
                logo,
                null,
                android.graphics.RectF(left, y, left + logoWidth, y + logoHeight),
                null,
            )
            y += logoBlock
            logo.recycle()
        }
        var baseline = y - metrics.ascent
        wrapped.forEachIndexed { index, (line, isHeading) ->
            val isTitle = index < titleLineCount
            val contactLine = isStoreContact(line)
            paint.isFakeBoldText = isTitle || isHeading || line.startsWith("Total Harga")
            // The store contact line is an annotation: smaller than the
            // customer info and the product list. TikTok stays on the left
            // and the store phone follows it on the same row.
            paint.textSize =
                if (contactLine) STORE_CONTACT_TEXT_SIZE * scale else RECEIPT_TEXT_SIZE * scale
            if (contactLine) {
                // Hard wall for the contact row: even when the TikTok handle
                // alone is wider than the separator column (an extreme case),
                // nothing is painted past the right edge.
                val rowRight = minOf(padding + wall, width - padding)
                canvas.save()
                canvas.clipRect(padding, 0f, rowRight, height.toFloat())
                val (leftRaw, phone) = splitContactRow(line)
                // The phone is right-aligned on the wall, so it always sits
                // on the right side of the receipt; the gap is the minimum
                // space kept between it and TikTok.
                val gap =
                    if (leftRaw.isEmpty() || phone.isEmpty()) 0f else CONTACT_COLUMN_GAP * scale
                // The row shrinks a step before any text is cut, so a long
                // TikTok handle still appears in full.
                paint.textSize = contactTextSize(
                    tiktok = leftRaw,
                    phone = phone,
                    wall = wall,
                    gap = gap,
                    measure = measure,
                    base = STORE_CONTACT_TEXT_SIZE * scale,
                    min = MIN_STORE_CONTACT_TEXT_SIZE * scale,
                )
                val (left, right) =
                    storeContactColumns(leftRaw, phone, wall, gap, measure)
                if (left.isNotEmpty()) canvas.drawText(left, padding, baseline, paint)
                if (right.isNotEmpty()) {
                    val x = storeContactX(
                        left = left,
                        right = right,
                        wall = wall,
                        gap = gap,
                        padding = padding,
                        pageWidth = width,
                        measure = measure,
                    )
                    canvas.drawText(right, x.coerceAtLeast(padding), baseline, paint)
                }
                canvas.restore()
            } else {
                val x = if (isTitle || line.startsWith(THANK_YOU)) {
                    (width - measure(line)) / 2f
                } else {
                    padding
                }
                canvas.drawText(line, x, baseline, paint)
            }
            baseline += lineHeight
        }
        return bitmap
    }

    private companion object {
        /**
         * Pixel scale of the whole receipt. The layout is written in one
         * unit and multiplied by this when drawn, so the shared PNG has
         * enough pixels for a phone chat width instead of being upscaled
         * (and blurred) by WhatsApp.
         */
        const val RECEIPT_SCALE = 4f

        /** Widest the receipt may get; long lines wrap before this. */
        const val MAX_RECEIPT_WIDTH = 720

        /** Body size of the receipt text, in bitmap pixels. */
        const val RECEIPT_TEXT_SIZE = 13f

        /** Store phone/TikTok rows, a step smaller than the body text. */
        const val STORE_CONTACT_TEXT_SIZE = 13f

        /** Smallest contact size before the row is cut instead of shrunk. */
        const val MIN_STORE_CONTACT_TEXT_SIZE = 9f

        /** Smallest blank space between TikTok and the store phone. */
        private const val CONTACT_COLUMN_GAP = 8f

        /**
         * True for the single store contact row (`TikTok`/`WA`). The phone-only
         * row is left-padded, so both labels are checked at the line start.
         */
        fun isStoreContact(line: String): Boolean =
            line.trimStart().startsWith("TikTok:") || line.trimStart().startsWith("WA:")

        /** Space above the logo or the first text line. */
        const val TOP_PADDING = 40f

        /** Space under the descent of the last text line. */
        const val BOTTOM_PADDING = 40f

        /** Tallest the logo may be drawn, so the text keeps most of the page. */
        const val MAX_LOGO_HEIGHT = 160f

        /** Space between the logo and the receipt title. */
        const val LOGO_GAP = 12f

    }
}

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

/**
 * Places TikTok on the left and the store phone next to it without either
 * crossing the wall or colliding with the other.
 *
 * The TikTok handle is never cut with `...`: it keeps its full text, and the
 * phone gets the room left after it and [gap]. Only when the phone alone is
 * wider than the wall is it cut. That keeps the row inside the wall and makes
 * overlap impossible for any pair of values.
 */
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

/**
 * Text size for the store contact row: [base] when both columns fit [wall],
 * smaller when they do not, so the TikTok handle and the store phone are
 * drawn whole instead of being cut. Never goes below [min]; if even that is
 * too wide, [storeContactColumns] still keeps the row inside the wall.
 *
 * Monospace advance scales linearly with the text size, so the size that
 * makes the pair fit is a ratio; the fixed [gap] is subtracted first.
 */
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
    // A 5% slack absorbs the rounding of the measured glyph advances: at the
    // exact ratio the pair can still measure a hair wider than the wall.
    val fit = base * available / textWidth * 0.95f
    return fit.coerceIn(min, base)
}

/**
 * x of the phone column of the store contact row.
 *
 * The phone ends on the separator column ([wall] from [padding]), capped at
 * the page edge so nothing crosses it: it is right-aligned whether TikTok is
 * drawn or not. [gap] only limits how far left it may start, which is
 * enforced by [storeContactColumns] before drawing.
 */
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
    // Never let the phone start inside the TikTok text.
    val minX = if (left.isEmpty()) padding else padding + measure(left) + gap
    return x.coerceAtLeast(minX)
}

/**
 * Splits a store contact row into its TikTok column and its phone column.
 *
 * The phone-only row is padded on the left so it ends at the wall; taking the
 * left side naively would then return the phone again and draw it twice. The
 * left column is trimmed, and the phone keeps its exact text.
 */
internal fun splitContactRow(line: String): Pair<String, String> {
    val phoneAt = line.indexOf("WA:")
    return if (phoneAt < 0) {
        line.trim() to ""
    } else {
        line.take(phoneAt).trim() to line.substring(phoneAt)
    }
}
