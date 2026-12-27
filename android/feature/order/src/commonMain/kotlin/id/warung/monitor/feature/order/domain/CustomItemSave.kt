package id.warung.monitor.feature.order.domain

/**
 * What a custom order item does when the cashier taps Simpan.
 *
 * [catalogName] is null when "Tambahkan ke master katalog" is unchecked, so
 * the caller only saves the product to the catalog when it is not null.
 */
data class CustomItemSaveDecision(
    val orderName: String,
    val price: Long,
    val catalogName: String?,
)

/** Returns the save decision, or null when the form is incomplete. */
fun decideCustomItemSave(
    name: String,
    price: Long,
    saveToCatalog: Boolean,
): CustomItemSaveDecision? {
    val trimmed = name.trim()
    if (trimmed.isEmpty() || price <= 0L) return null
    return CustomItemSaveDecision(
        orderName = trimmed,
        price = price,
        catalogName = if (saveToCatalog) trimmed else null,
    )
}
