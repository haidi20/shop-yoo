package id.warung.monitor.feature.order.domain

import java.text.NumberFormat
import java.util.Locale

/** Formats a number with Indonesian thousands separators (`.`). */
fun formatNumberOnly(amount: Long): String =
    NumberFormat.getInstance(Locale.forLanguageTag("id-ID")).format(amount)

/** Formats an amount as `IDR 12.000`. */
fun formatIdr(amount: Long): String = "IDR ${formatNumberOnly(amount)}"

/**
 * Receipt text shared with the customer.
 *
 * Layout follows the last Gemini revision: only name, phone, order date,
 * payment, products, shipping, discount, total and the thank-you line. Qty is
 * on its own line under the product without parentheses.
 */
fun buildOrderText(
    state: CreateOrderUiState,
    store: StoreSettings = StoreSettings(),
): String = buildString {
    appendLine("*${store.receiptTitle}*")
    if (store.showTiktok && store.tiktokHandle.isNotEmpty()) {
        appendLine("TikTok : ${store.tiktokHandle}")
    }
    if (store.showPhone && store.phone.isNotBlank()) {
        appendLine("No HP Toko : ${store.phone.trim()}")
    }
    appendLine("===============================")
    appendLine("Nama : ${state.customer.name}")
    if (state.customer.phone.isNotBlank()) {
        appendLine("No. HP : +${state.customer.phone}")
    }
    appendLine("Tgl Pesanan : ${state.customer.dateText}")
    if (state.paymentMethod.isNotBlank()) {
        appendLine("Pembayaran : ${state.paymentMethod}")
    }
    appendLine("-------------------------------")
    if (state.mode == OrderScreenMode.ChargeWithoutCatalog) {
        val desc = state.customChargeDesc.ifBlank { "Pesanan Custom" }
        appendLine(desc)
        appendLine("Qty 1 ${formatIdr(state.activeSubtotal)}")
    } else {
        state.selectedItems.forEach { item ->
            appendLine(item.product.name)
            appendLine("Qty ${item.qty} ${formatIdr(item.product.price * item.qty)}")
        }
    }
    appendLine("-------------------------------")
    if (state.shippingValue > 0L) {
        appendLine("Ongkir : ${formatIdr(state.shippingValue)}")
    }
    if (state.discountValue > 0L) {
        appendLine("Diskon : -${formatIdr(state.discountValue)}")
    }
    if (state.taxValue > 0L) {
        appendLine("Pajak : ${formatIdr(state.taxValue)}")
    }
    appendLine("*Total Harga : ${formatIdr(state.grandTotal)}*")
    appendLine("===============================")
    if (state.customInstructions.isNotBlank()) {
        appendLine("Catatan: ${state.customInstructions}")
    }
    appendLine("TERIMA KASIH SUDAH ORDER")
}
