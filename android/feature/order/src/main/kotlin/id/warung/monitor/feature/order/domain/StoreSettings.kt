package id.warung.monitor.feature.order.domain

/**
 * Store identity printed on the receipt header.
 *
 * [showPhone] and [showTiktok] hide a row on the receipt without erasing the
 * saved value, so the cashier can turn it back on later. [timeZone] decides
 * how UTC instants are displayed; it defaults to WITA. [logo] is the optional
 * PNG drawn above the receipt title; null means there is no logo, and
 * [showLogo] hides it on the receipt without deleting it.
 */
data class StoreSettings(
    val name: String = "Cemilin Pempek Samarinda",
    val phone: String = "",
    val tiktok: String = "",
    val showPhone: Boolean = true,
    val showTiktok: Boolean = true,
    val timeZone: TimeZoneSetting = TimeZoneSetting.DEFAULT,
    val logo: ByteArray? = null,
    val showLogo: Boolean = true,
) {
    /** Receipt title; never empty even when the name field is cleared. */
    val receiptTitle: String
        get() = name.trim().ifBlank { "Cemilin Pempek Samarinda" }.uppercase()

    /** `@handle`, adding the `@` when the cashier typed only the username. */
    val tiktokHandle: String
        get() = tiktok.trim().removePrefix("@")
            .let { if (it.isBlank()) "" else "@$it" }

    val hasLogo: Boolean
        get() = logo != null && logo.isNotEmpty()

    /** True only when a logo exists and the cashier did not hide it. */
    val showsLogoOnReceipt: Boolean
        get() = hasLogo && showLogo

    // ByteArray compares by reference; the logo must compare by content so a
    // Room round trip still equals the value the cashier just picked.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StoreSettings) return false
        return name == other.name &&
            phone == other.phone &&
            tiktok == other.tiktok &&
            showPhone == other.showPhone &&
            showTiktok == other.showTiktok &&
            timeZone == other.timeZone &&
            logo.contentEquals(other.logo) &&
            showLogo == other.showLogo
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + phone.hashCode()
        result = 31 * result + tiktok.hashCode()
        result = 31 * result + showPhone.hashCode()
        result = 31 * result + showTiktok.hashCode()
        result = 31 * result + timeZone.hashCode()
        result = 31 * result + (logo?.contentHashCode() ?: 0)
        result = 31 * result + showLogo.hashCode()
        return result
    }
}
