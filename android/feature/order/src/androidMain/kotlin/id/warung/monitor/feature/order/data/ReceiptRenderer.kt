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
        const val RECEIPT_SCALE = ReceiptSpec.SCALE

        /** Widest the receipt may get; long lines wrap before this. */
        const val MAX_RECEIPT_WIDTH = ReceiptSpec.MAX_WIDTH

        /** Body size of the receipt text, in bitmap pixels. */
        const val RECEIPT_TEXT_SIZE = ReceiptSpec.TEXT_SIZE

        /** Store phone/TikTok rows, a step smaller than the body text. */
        const val STORE_CONTACT_TEXT_SIZE = ReceiptSpec.CONTACT_TEXT_SIZE

        /** Smallest contact size before the row is cut instead of shrunk. */
        const val MIN_STORE_CONTACT_TEXT_SIZE = ReceiptSpec.MIN_CONTACT_TEXT_SIZE

        /** Smallest blank space between TikTok and the store phone. */
        private const val CONTACT_COLUMN_GAP = ReceiptSpec.CONTACT_GAP

        /** Space above the logo or the first text line. */
        const val TOP_PADDING = ReceiptSpec.TOP_PADDING

        /** Space under the descent of the last text line. */
        const val BOTTOM_PADDING = ReceiptSpec.BOTTOM_PADDING

        /** Tallest the logo may be drawn, so the text keeps most of the page. */
        const val MAX_LOGO_HEIGHT = ReceiptSpec.MAX_LOGO_HEIGHT

        /** Space between the logo and the receipt title. */
        const val LOGO_GAP = ReceiptSpec.LOGO_GAP

    }
}
