package id.warung.monitor.feature.order.domain

import java.text.NumberFormat
import java.util.Locale

/** Formats a number with Indonesian thousands separators (`.`). */
fun formatNumberOnly(amount: Long): String =
    NumberFormat.getInstance(Locale.forLanguageTag("id-ID")).format(amount)

/** Formats an amount as `IDR 12.000`. */
fun formatIdr(amount: Long): String = "IDR ${formatNumberOnly(amount)}"

/** Width of the receipt separators; qty and price lines align to it too. */
private const val RECEIPT_WIDTH = 31

/**
 * One receipt line with [left] at the start and [right] pushed to the right
 * edge, so the price sits in a column under the totals instead of trailing
 * the qty. A single space separates them when the line is too long.
 */
internal fun alignedReceiptLine(left: String, right: String): String {
    val gap = RECEIPT_WIDTH - left.length - right.length
    return if (gap > 0) left + " ".repeat(gap) + right else "$left $right"
}

/**
 * Receipt text shared with the customer.
 *
 * Layout follows the last Gemini revision: only name, phone, order date,
 * payment, products, shipping, discount, total and the thank-you line. Qty is
 * on its own line under the product without parentheses, with the price
 * right-aligned on the same line.
 */
fun buildOrderText(
    state: CreateOrderUiState,
    store: StoreSettings = StoreSettings(),
): String = buildString {
    if (store.receiptTitle.isNotEmpty()) appendLine("*${store.receiptTitle}*")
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
        appendLine(alignedReceiptLine("Qty 1", formatIdr(state.activeSubtotal)))
    } else {
        state.selectedItems.forEach { item ->
            appendLine(item.product.name)
            appendLine(
                alignedReceiptLine(
                    "Qty ${item.qty}",
                    formatIdr(item.product.price * item.qty),
                ),
            )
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
