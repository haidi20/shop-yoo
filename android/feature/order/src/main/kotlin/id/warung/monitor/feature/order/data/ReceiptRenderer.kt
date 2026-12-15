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
        // Wrap long product names so no text is cut off at the right edge.
        val wrapped = lines.flatMap { line ->
            var rest = line
            val out = mutableListOf<String>()
            while (rest.isNotEmpty()) {
                val fit = paint.breakText(rest, true, width - padding * 2, null)
                    .coerceAtLeast(1)
                out += rest.take(fit)
                rest = rest.drop(fit)
            }
            if (out.isEmpty()) out += ""
            out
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
