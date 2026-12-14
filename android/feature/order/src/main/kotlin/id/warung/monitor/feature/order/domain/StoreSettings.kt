package id.warung.monitor.feature.order.domain

/**
 * Store identity printed on the receipt header.
 *
 * [showPhone] and [showTiktok] hide a row on the receipt without erasing the
 * saved value, so the cashier can turn it back on later. [timeZone] decides
 * how UTC instants are displayed; it defaults to WITA.
 */
data class StoreSettings(
    val name: String = "Cemilin Pempek Samarinda",
    val phone: String = "",
    val tiktok: String = "",
    val showPhone: Boolean = true,
    val showTiktok: Boolean = true,
    val timeZone: TimeZoneSetting = TimeZoneSetting.DEFAULT,
) {
    /** Receipt title; never empty even when the name field is cleared. */
    val receiptTitle: String
        get() = name.trim().ifBlank { "Cemilin Pempek Samarinda" }.uppercase()

    /** `@handle`, adding the `@` when the cashier typed only the username. */
    val tiktokHandle: String
        get() = tiktok.trim().removePrefix("@")
            .let { if (it.isBlank()) "" else "@$it" }
}
