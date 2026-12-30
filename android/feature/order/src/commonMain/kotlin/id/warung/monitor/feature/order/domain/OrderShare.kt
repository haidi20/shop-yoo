package id.warung.monitor.feature.order.domain

/** Formats a number with Indonesian thousands separators (`.`). */
fun formatNumberOnly(amount: Long): String {
    if (amount == 0L) return "0"
    val negative = amount < 0L
    val digits = amount.toString().removePrefix("-")
    val grouped = buildString(digits.length + digits.length / 3) {
        val firstGroup = digits.length % 3
        var index = 0
        if (firstGroup > 0) {
            append(digits.substring(0, firstGroup))
            index = firstGroup
        }
        while (index < digits.length) {
            if (isNotEmpty()) append('.')
            append(digits.substring(index, index + 3))
            index += 3
        }
    }
    return if (negative) "-$grouped" else grouped
}

/** Formats an amount as `Rp 12.000`. */
fun formatIdr(amount: Long): String = "Rp ${formatNumberOnly(amount)}"

/** Formats an amount as `12.000`, without the `Rp` currency prefix. */
fun formatAmount(amount: Long): String = formatNumberOnly(amount)

/** Width of the receipt separators; qty and price lines align to it too. */
private const val RECEIPT_WIDTH = 31

/** Indent of the qty line under a product name, so it reads as its detail. */
private const val ITEM_INDENT = "  "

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
 * Item line: `  2x 80.000` indented under the product name and the item
 * total `160.000` at the right edge.
 *
 * The number after `x` is the unit price, matching what the cashier sees in
 * the catalog; the right-aligned amount is `unit price * qty`, so the line
 * can be checked against the product price at a glance. The indent keeps the
 * qty from lining up with the product name, so the name stays the heading.
 */
internal fun itemReceiptLine(qty: Int, unitPrice: Long, total: Long): String =
    alignedReceiptLine(
        left = ITEM_INDENT + "${qty}x ${formatAmount(unitPrice)}",
        right = formatAmount(total),
    )

/**
 * Receipt text shared with the customer.
 *
 * Layout follows the last Gemini revision: only name, phone, order date,
 * payment, products, subtotal, shipping, discount, total and the thank-you
 * line. The qty line under a product reads `2x 80.000` with `160.000` at the
 * right edge: unit price next to the qty, item total on the right, no `Rp`.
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
    appendLine("===============================")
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
    appendLine("-------------------------------")
    if (state.mode == OrderScreenMode.ChargeWithoutCatalog) {
        val desc = state.customChargeDesc.ifBlank { "Pesanan Custom" }
        appendLine(desc)
        appendLine(itemReceiptLine(1, state.activeSubtotal, state.activeSubtotal))
    } else {
        state.selectedItems.forEach { item ->
            appendLine(item.product.name)
            appendLine(
                itemReceiptLine(
                    qty = item.qty,
                    unitPrice = item.product.price,
                    total = saturatingMultiply(item.product.price, item.qty.toLong()),
                ),
            )
        }
    }
    appendLine("-------------------------------")
    // One item already prints its amount on the qty line, so repeating it as
    // Subtotal would show the same number twice. With several items (or a
    // charge without catalog) the sum is still useful above the extras.
    if (state.selectedItems.size > 1 || state.mode == OrderScreenMode.ChargeWithoutCatalog) {
        appendLine(receiptField("Subtotal", formatIdr(state.activeSubtotal)))
    }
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
    appendLine("===============================")
    if (state.customInstructions.isNotBlank()) {
        appendLine("Catatan: ${state.customInstructions}")
    }
    appendLine("TERIMA KASIH SUDAH ORDER")
}
