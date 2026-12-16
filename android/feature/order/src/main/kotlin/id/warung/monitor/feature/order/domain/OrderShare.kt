package id.warung.monitor.feature.order.domain

import java.text.NumberFormat
import java.util.Locale

/** Formats a number with Indonesian thousands separators (`.`). */
fun formatNumberOnly(amount: Long): String =
    NumberFormat.getInstance(Locale.forLanguageTag("id-ID")).format(amount)

/** Formats an amount as `Rp 12.000`. */
fun formatIdr(amount: Long): String = "Rp ${formatNumberOnly(amount)}"

/** Width of the receipt separators; qty and price lines align to it too. */
internal const val RECEIPT_WIDTH = 31

/**
 * Empty columns kept on the right of the separator wall. The receipt is
 * shared as a photo that WhatsApp scales to the chat width, so the text size
 * on screen depends on the ratio of text to image width: this blank margin
 * makes every glyph smaller in WhatsApp without shrinking the font.
 */
internal const val COLUMN_MARGIN = 11

/** Separator filling the whole receipt column. */
internal fun receiptSeparator(char: Char): String = char.toString().repeat(RECEIPT_WIDTH)

/**
 * Column where every `:` starts, so the labels line up both in the customer
 * block (`Nama`, `No. HP`, `Tgl Pesanan`, `Pembayaran`) and in the totals
 * block (`Ongkir`, `Diskon`, `Pajak`, `Total Harga`).
 */
private const val LABEL_WIDTH = 12

/** `label` padded to [LABEL_WIDTH] followed by `: value`. */
internal fun receiptField(label: String, value: String): String =
    label.padEnd(LABEL_WIDTH) + ": " + value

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
    // One contact line under the title: TikTok on the left, the store phone on
    // the right edge. The renderer draws it smaller than the customer info
    // and the product list.
    val tiktokRow = "TikTok: ${store.tiktokHandle}"
        .takeIf { store.showTiktok && store.tiktokHandle.isNotEmpty() }
    val phoneRow = "WA: ${store.phone.trim()}"
        .takeIf { store.showPhone && store.phone.isNotBlank() }
    when {
        tiktokRow != null && phoneRow != null ->
            appendLine(alignedReceiptLine(tiktokRow, phoneRow))
        tiktokRow != null -> appendLine(tiktokRow)
        phoneRow != null -> appendLine(alignedReceiptLine("", phoneRow))
    }
    appendLine(receiptSeparator('='))
    appendLine(receiptField("Nama", state.customer.name))
    if (state.customer.phone.isNotBlank()) {
        // The cashier types the number by hand, already with its `08`/`62`
        // prefix, so the receipt prints it exactly as entered: no `+`.
        appendLine(receiptField("No. HP", state.customer.phone))
    }
    appendLine(receiptField("Tgl Pesanan", state.customer.dateText))
    if (state.paymentMethod.isNotBlank()) {
        appendLine(receiptField("Pembayaran", state.paymentMethod))
    }
    appendLine(receiptSeparator('-'))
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
    appendLine(receiptSeparator('-'))
    if (state.shippingValue > 0L) {
        appendLine(receiptField("Ongkir", formatIdr(state.shippingValue)))
    }
    if (state.discountValue > 0L) {
        appendLine(receiptField("Diskon", "-${formatIdr(state.discountValue)}"))
    }
    if (state.taxValue > 0L) {
        appendLine(receiptField("Pajak", formatIdr(state.taxValue)))
    }
    appendLine("*${receiptField("Total Harga", formatIdr(state.grandTotal))}*")
    appendLine(receiptSeparator('='))
    if (state.customInstructions.isNotBlank()) {
        appendLine("Catatan: ${state.customInstructions}")
    }
    appendLine("TERIMA KASIH SUDAH ORDER")
}
