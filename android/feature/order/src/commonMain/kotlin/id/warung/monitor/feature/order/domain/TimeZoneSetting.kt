package id.warung.monitor.feature.order.domain

import kotlinx.datetime.TimeZone

/**
 * A time zone the cashier can pick under Settings.
 *
 * Instants are always stored in UTC (epoch millis); the zone is only used when
 * a value is shown to the user or grouped into a day.
 */
enum class TimeZoneSetting(val zoneId: String, val label: String) {
    Wita("Asia/Makassar", "WITA - Makassar, Kalimantan (UTC+8)"),
    Wib("Asia/Jakarta", "WIB - Jakarta (UTC+7)"),
    Wit("Asia/Jayapura", "WIT - Jayapura (UTC+9)"),
    Utc("UTC", "UTC"),
    ;

    val zone: TimeZone
        get() = TimeZone.of(zoneId)

    /** Formats epoch millis in this zone as `dd MMM yyyy HH:mm`. */
    fun format(epochMillis: Long): String =
        formatIndonesianDayAndClock(epochMillis, zone)

    companion object {
        /** WITA is the default; a missing or unknown saved value falls back to it. */
        val DEFAULT: TimeZoneSetting = Wita

        fun fromSaved(value: String?): TimeZoneSetting =
            entries.firstOrNull { it.zoneId == value } ?: DEFAULT
    }
}
