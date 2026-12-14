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
        val lineHeight = 38f
        val lines = buildOrderText(state, store).replace("*", "").lines()
        val height = (lines.size * lineHeight + 140f).toInt().coerceAtLeast(480)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.parseColor("#F8F8F6"))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#1A1A1A")
            textSize = 25f
            typeface = Typeface.MONOSPACE
        }
        var y = 70f
        lines.forEachIndexed { index, line ->
            paint.isFakeBoldText = index == 0 || line.startsWith("Total Harga")
            canvas.drawText(line, 44f, y, paint)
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
}
