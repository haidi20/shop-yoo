package id.warung.monitor.feature.order.sync

import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** `shop-yoo-backup-YYYYMMDD-HHmm.jsonl` in UTC, stable across devices. */
fun backupFileName(epochMillis: Long): String {
    val dateTime = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.UTC)
    fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')
    val date = dateTime.date
    return "shop-yoo-backup-" +
        pad(date.year, 4) +
        pad(date.month.number, 2) +
        pad(date.day, 2) +
        "-" +
        pad(dateTime.hour, 2) +
        pad(dateTime.minute, 2) +
        ".jsonl"
}
