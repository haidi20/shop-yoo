package id.warung.monitor.feature.order.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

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
        zone: ZoneId = TimeZoneSetting.DEFAULT.zone,
        now: Long = System.currentTimeMillis(),
        date: LocalDate? = null,
    ): HistoryWindow? {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val firstDay: LocalDate
        val lastDay: LocalDate
        when (this) {
            Today -> {
                firstDay = today
                lastDay = today
            }
            Week -> {
                firstDay = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                lastDay = firstDay.plusDays(6)
            }
            Month -> {
                firstDay = today.withDayOfMonth(1)
                lastDay = today.withDayOfMonth(today.lengthOfMonth())
            }
            Date -> {
                val picked = date ?: return null
                firstDay = picked
                lastDay = picked
            }
        }
        return HistoryWindow(
            start = firstDay.atStartOfDay(zone).toInstant().toEpochMilli(),
            end = lastDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
    }
}
