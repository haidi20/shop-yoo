package id.warung.monitor.feature.order.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.buildOrderText
import java.net.URLEncoder

/**
 * Sends the receipt to WhatsApp Business when installed, then WhatsApp, and
 * finally falls back to a `wa.me` text link.
 */
object OrderShareHelper {

    fun shareOrderToWhatsApp(
        context: Context,
        state: CreateOrderUiState,
        store: StoreSettings = StoreSettings(),
    ) {
        val messageText = buildOrderText(state, store)
        val receiptUri = ReceiptRenderer(context).render(state, store)
        val targetPackage = when {
            isPackageInstalled(context, "com.whatsapp.w4b") -> "com.whatsapp.w4b"
            isPackageInstalled(context, "com.whatsapp") -> "com.whatsapp"
            else -> null
        }
        try {
            if (receiptUri != null) {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, receiptUri)
                    putExtra(Intent.EXTRA_TEXT, messageText)
                    if (state.customer.phone.isNotBlank()) {
                        putExtra("jid", "${state.customer.phone}@s.whatsapp.net")
                    }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (targetPackage != null) setPackage(targetPackage)
                }
                context.startActivity(Intent.createChooser(sendIntent, "Kirim Invoice Order"))
            } else if (state.customer.phone.isNotBlank()) {
                val encoded = URLEncoder.encode(messageText, "UTF-8")
                val url = "https://wa.me/${state.customer.phone}?text=$encoded"
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal membuka WhatsApp: ${e.message}", Toast.LENGTH_SHORT)
                .show()
        }
    }

    /** Shares one saved order again, using the same receipt format as the form. */
    fun shareSavedOrder(
        context: Context,
        saved: OrderWithItems,
        store: StoreSettings = StoreSettings(),
    ) {
        shareOrderToWhatsApp(context, OrderMapper.toReceiptState(saved, store), store)
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: Exception) {
        false
    }
}
