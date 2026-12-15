package id.warung.monitor.feature.order.domain

/** One editable payment method offered on the order form. */
data class PaymentMethod(
    val id: String,
    val name: String,
)

/**
 * Starting list for a fresh install.
 *
 * Only dev builds copy it into Room; production starts empty and the cashier
 * adds methods from Settings.
 */
fun defaultPaymentMethods(): List<PaymentMethod> = listOf(
    PaymentMethod(id = "qris", name = "QRIS"),
    PaymentMethod(id = "transfer", name = "Transfer Bank (BCA / Mandiri)"),
    PaymentMethod(id = "cash", name = "COD / Tunai"),
    PaymentMethod(id = "ewallet", name = "E-Wallet (GoPay / DANA)"),
)
