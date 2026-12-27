package id.warung.monitor.core.ui.format

import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

/**
 * Local wall-clock formatting shared by every feature screen.
 *
 * All maths runs on epoch milliseconds so callers never juggle platform
 * `Date` objects and JVM tests stay deterministic with a fixed [zone].
 */
object TimeFormat {
    /** Formats [epochMillis] as local `yyyy-MM-dd HH:mm:ss` for analysis frames. */
    fun dateTime(
        epochMillis: Long,
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): String {
        val local = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone)
        return "${local.year.toString().padStart(4, '0')}-${local.month.number.pad2()}-" +
            "${local.day.pad2()} ${local.hour.pad2()}:${local.minute.pad2()}:" +
            local.second.pad2()
    }

    /** Formats [epochMillis] as local `HH:mm:ss`, matching the Home caption. */
    fun clock(
        epochMillis: Long,
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): String {
        val local = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone)
        return "${local.hour.pad2()}:${local.minute.pad2()}:${local.second.pad2()}"
    }

    /**
     * Human age of [epochMillis] relative to [nowMillis], e.g. "12 detik lalu".
     *
     * Falls back to a clock reading once the age crosses an hour so a stale
     * snapshot is still pinned to a real time instead of an ever-growing number.
     * A future timestamp (clock skew) is reported as "baru saja" rather than a
     * negative age.
     */
    fun age(
        epochMillis: Long,
        nowMillis: Long,
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): String {
        val ageSeconds = (nowMillis - epochMillis) / 1_000L
        return when {
            ageSeconds < 1L -> "baru saja"
            ageSeconds < 60L -> "$ageSeconds detik lalu"
            ageSeconds < 3_600L -> "${ageSeconds / 60L} menit lalu"
            else -> "${clock(epochMillis, zone)}"
        }
    }
}

private fun Int.pad2(): String = toString().padStart(2, '0')
