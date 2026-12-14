package id.warung.monitor.feature.order.domain

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Boundary between storage and display for dates.
 *
 * Room stores timestamps as UTC epoch millis. A wall-clock value typed in the
 * cashier's zone is converted to UTC before it is saved, and milliseconds are
 * converted back to that zone only when they are shown.
 */
object UtcStorage {

    /** One instant as UTC epoch millis; the zone only interprets the input. */
    fun toEpochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone)
        .toInstant()
        .toEpochMilli()

    /** The wall-clock date and time of [epochMillis] in [zone]. */
    fun toLocal(epochMillis: Long, zone: ZoneId): ZonedDateTime =
        Instant.ofEpochMilli(epochMillis).atZone(zone)
}
