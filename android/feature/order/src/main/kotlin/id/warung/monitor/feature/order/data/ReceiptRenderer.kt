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

/**
 * Renders the receipt text to a PNG in the app cache and returns a
 * shareable `FileProvider` URI.
 *
 * The image is light on purpose (thermal receipt look) even when the app runs
 * in dark mode, so the customer receives a readable invoice in WhatsApp.
 */
class ReceiptRenderer(private val context: Context) {

    fun render(state: CreateOrderUiState, store: StoreSettings = StoreSettings()): Uri? = try {
        val width = 720
        val padding = 44f
        val lineHeight = 38f
        val lines = buildOrderText(state, store).replace("*", "").lines()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#1A1A1A")
            textSize = 25f
            typeface = Typeface.MONOSPACE
        }
        // The logo sits above the title, centered and capped so a square or
        // wide image never pushes the receipt text off the page.
        val logo = if (store.showsLogoOnReceipt) LogoImage.decode(store.logo) else null
        val logoRatio = logo?.let { image ->
            minOf((width - padding * 2) / image.width, MAX_LOGO_HEIGHT / image.height, 1f)
        }
        val logoHeight = logo?.let { (it.height * (logoRatio ?: 1f)).toInt() } ?: 0
        val wrapped = lines.flatMap { line ->
            wrapLine(line, width - padding * 2) { text -> paint.measureText(text) }
        }
        val height = (wrapped.size * lineHeight + 140f + logoHeight + LOGO_GAP)
            .toInt().coerceAtLeast(480)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.parseColor("#F8F8F6"))
        var y = 70f
        if (logo != null && logoRatio != null) {
            val drawWidth = (logo.width * logoRatio).toInt()
            val drawHeight = (logo.height * logoRatio).toInt()
            val left = ((width - drawWidth) / 2f)
            canvas.drawBitmap(
                logo,
                null,
                android.graphics.RectF(left, y - 40f, left + drawWidth, y - 40f + drawHeight),
                null,
            )
            y += drawHeight + LOGO_GAP
            logo.recycle()
        }
        wrapped.forEachIndexed { index, line ->
            paint.isFakeBoldText = index == 0 || line.startsWith("Total Harga")
            canvas.drawText(line, padding, y, paint)
            y += lineHeight
        }
        val dir = File(context.cacheDir, "invoices").apply { mkdirs() }
        val file = File(dir, "invoice_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } catch (_: Exception) {
        null
    }

    private companion object {
        /** Tallest the logo may be drawn, so the text keeps most of the page. */
        const val MAX_LOGO_HEIGHT = 160f

        /** Space between the logo and the receipt title. */
        const val LOGO_GAP = 24f

    }
}

/**
 * Splits [line] into lines that fit [maxWidth] pixels at word boundaries.
 *
 * A qty line (`Qty 2 ... IDR 160.000`) is split at the last space before the
 * price so the amount stays whole on the right; any other line wraps word by
 * word, and a single word wider than the page is cut as a last resort.
 * Continuation lines of a product name get [WRAP_INDENT].
 */
internal fun wrapLine(
    line: String,
    maxWidth: Float,
    measure: (String) -> Float,
): List<String> {
    if (line.isEmpty()) return listOf("")
    if (measure(line) <= maxWidth) return listOf(line)
    // A qty line is split before the amount so "IDR 160.000" moves as a whole
    // to the next line instead of being cut mid-number.
    val qtySplit = if (line.startsWith("Qty ")) line.indexOf(" IDR ") + 1 else -1
    if (qtySplit > 0 && measure(line.take(qtySplit).trimEnd()) <= maxWidth) {
        return listOf(line.take(qtySplit).trimEnd(), line.substring(qtySplit))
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
