package id.warung.monitor.feature.order.domain

import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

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
        zone: TimeZone,
    ): Long = LocalDateTime(year, month, day, hour, minute)
        .toInstant(zone)
        .toEpochMilliseconds()

    /** The wall-clock date and time of [epochMillis] in [zone]. */
    fun toLocal(epochMillis: Long, zone: TimeZone): LocalDateTime =
        Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone)
}
