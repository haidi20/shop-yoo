package id.warung.monitor.feature.order.domain

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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

    val zone: ZoneId
        get() = ZoneId.of(zoneId)

    /** Formats epoch millis in this zone as `dd MMMM yyyy HH:mm`. */
    fun format(epochMillis: Long): String =
        DateTimeFormatter.ofPattern("dd MMMM yyyy HH:mm", Locale.forLanguageTag("id-ID"))
            .format(Instant.ofEpochMilli(epochMillis).atZone(zone))

    companion object {
        /** WITA is the default; a missing or unknown saved value falls back to it. */
        val DEFAULT: TimeZoneSetting = Wita

        fun fromSaved(value: String?): TimeZoneSetting =
            entries.firstOrNull { it.zoneId == value } ?: DEFAULT
    }
}
