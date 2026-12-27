package id.warung.monitor.feature.order.domain

import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

private val INDONESIAN_MONTHS = listOf(
    "Jan",
    "Feb",
    "Mar",
    "Apr",
    "Mei",
    "Jun",
    "Jul",
    "Agu",
    "Sep",
    "Okt",
    "Nov",
    "Des",
)

private val MONTH_BY_LABEL = INDONESIAN_MONTHS
    .mapIndexed { index, label -> label.lowercase() to index + 1 }
    .toMap()

private val ORDER_DATE_PATTERN = Regex(
    """^(\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})(?:\s+(\d{1,2}):(\d{2}))?$""",
)

internal fun formatIndonesianDay(date: LocalDate): String =
    "${date.day.pad2()} ${INDONESIAN_MONTHS[date.month.number - 1]} ${date.year.pad4()}"

internal fun formatIndonesianDayMonth(date: LocalDate): String =
    "${date.day.pad2()} ${INDONESIAN_MONTHS[date.month.number - 1]}"

internal fun formatIndonesianDayAndClock(dateTime: LocalDateTime): String =
    "${formatIndonesianDay(dateTime.date)} ${dateTime.hour.pad2()}:${dateTime.minute.pad2()}"

internal fun formatIndonesianDayAndClock(epochMillis: Long, zone: TimeZone): String =
    formatIndonesianDayAndClock(
        Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone),
    )

internal fun formatIndonesianClock(epochMillis: Long, zone: TimeZone): String {
    val local = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone)
    return "${local.hour.pad2()}:${local.minute.pad2()}"
}

internal fun parseIndonesianDayAndClock(text: String): LocalDateTime? {
    val match = ORDER_DATE_PATTERN.matchEntire(text.trim()) ?: return null
    val day = match.groupValues[1].toIntOrNull() ?: return null
    val month = MONTH_BY_LABEL[match.groupValues[2].lowercase()] ?: return null
    val year = match.groupValues[3].toIntOrNull() ?: return null
    val hour = match.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
    val minute = match.groupValues[5].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
    if (hour !in 0..23 || minute !in 0..59) return null
    return runCatching { LocalDateTime(year, month, day, hour, minute) }.getOrNull()
}

internal fun parseIndonesianDay(text: String): LocalDate? =
    parseIndonesianDayAndClock(text)?.date

/** Material date pickers exchange UTC-midnight millis, never local instants. */
internal fun datePickerMillis(date: LocalDate): Long =
    date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

internal fun dateFromPickerMillis(millis: Long): LocalDate =
    Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.UTC).date

private fun Int.pad2(): String = toString().padStart(2, '0')

private fun Int.pad4(): String = toString().padStart(4, '0')
