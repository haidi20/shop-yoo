package id.warung.monitor.feature.order.domain

/** One editable payment method offered on the order form. */
data class PaymentMethod(
    val id: String,
    val name: String,
)

/**
 * Starting list for a fresh install.
 *
 * Every build copies it into Room once (dev and production alike); afterwards
 * the cashier edits the list from Settings.
 */
fun defaultPaymentMethods(): List<PaymentMethod> = listOf(
    PaymentMethod(id = "qris", name = "QRIS"),
    PaymentMethod(id = "transfer", name = "Transfer Bank (BCA / Mandiri)"),
    PaymentMethod(id = "cash", name = "COD / Tunai"),
    PaymentMethod(id = "ewallet", name = "E-Wallet (GoPay / DANA)"),
)
