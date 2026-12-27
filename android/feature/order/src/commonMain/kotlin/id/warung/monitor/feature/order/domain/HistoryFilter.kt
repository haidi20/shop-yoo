package id.warung.monitor.feature.order.domain

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/**
 * Half-open millisecond range `[start, end)` of a history filter.
 *
 * The upper bound is exclusive so an order saved exactly at midnight belongs
 * to the new day, never to both days.
 */
data class HistoryWindow(
    val start: Long,
    val end: Long,
) {
    operator fun contains(instant: Long): Boolean = instant >= start && instant < end
}

/**
 * Time range of the transaction history on Home.
 *
 * The range is judged on the order's `created_at` instant in the store's zone,
 * so an order typed at 23:30 WITA still counts as today even though Room keeps
 * it as UTC. "This week" is the calendar week starting Monday, and "this
 * month" is the calendar month, both in that same zone.
 *
 * [Date] is the chip the cashier fills from the date picker: it has no range
 * of its own until a [LocalDate] is picked, and then it matches that one day.
 */
enum class HistoryFilter(val label: String, val emptySuffix: String) {
    Today("Hari ini", "hari ini"),
    Week("Minggu ini", "minggu ini"),
    Month("Bulan ini", "bulan ini"),
    Date("Pilih tanggal", "pada tanggal itu"),
    ;

    /** SQL `WHERE created_at >= start AND created_at < end` bounds. */
    fun window(
        zone: TimeZone = TimeZoneSetting.DEFAULT.zone,
        now: Long = Clock.System.now().toEpochMilliseconds(),
        date: LocalDate? = null,
    ): HistoryWindow? {
        val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
        val firstDay: LocalDate
        val lastDay: LocalDate
        when (this) {
            Today -> {
                firstDay = today
                lastDay = today
            }
            Week -> {
                firstDay = today.minus(today.dayOfWeek.ordinal, DateTimeUnit.DAY)
                lastDay = firstDay.plus(6, DateTimeUnit.DAY)
            }
            Month -> {
                firstDay = LocalDate(today.year, today.month, 1)
                lastDay = firstDay.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
            }
            Date -> {
                val picked = date ?: return null
                firstDay = picked
                lastDay = picked
            }
        }
        return HistoryWindow(
            start = firstDay.atStartOfDayIn(zone).toEpochMilliseconds(),
            end = lastDay.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds(),
        )
    }
}
