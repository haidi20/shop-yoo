package id.warung.monitor.feature.order.data

import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings

/**
 * Shares the receipt as a PNG photo.
 *
 * The system share sheet is always shown so the cashier can pick any app
 * (WhatsApp, WhatsApp Business, Telegram, email, Drive, ...). When the image
 * cannot be rendered nothing is shared, so the user never receives a
 * text-only receipt by accident.
 */
object OrderShareHelper {

    fun shareOrder(
        context: Context,
        state: CreateOrderUiState,
        store: StoreSettings = StoreSettings(),
    ) {
        val receiptUri = ReceiptRenderer(context).render(state, store)
        if (receiptUri == null) {
            Toast.makeText(
                context,
                "Gagal membuat gambar struk",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, receiptUri)
                // Some receivers read the stream only from ClipData; both are
                // set so the photo arrives with the read permission attached.
                clipData = ClipData.newRawUri("struk", receiptUri)
                if (state.customer.phone.isNotBlank()) {
                    putExtra("jid", "${state.customer.phone}@s.whatsapp.net")
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Kirim Invoice Order").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal membagikan struk: ${e.message}", Toast.LENGTH_SHORT)
                .show()
        }
    }

    /** Shares one saved order again, using the same receipt format as the form. */
    fun shareSavedOrder(
        context: Context,
        saved: OrderWithItems,
        store: StoreSettings = StoreSettings(),
    ) {
        shareOrder(context, OrderMapper.toReceiptState(saved, store), store)
    }
}
