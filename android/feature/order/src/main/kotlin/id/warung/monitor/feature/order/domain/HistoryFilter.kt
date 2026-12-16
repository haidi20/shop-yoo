package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderWithItems
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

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

    /** Orders inside this range, newest first; [date] fills [Date]. */
    fun apply(
        orders: List<OrderWithItems>,
        zone: ZoneId = TimeZoneSetting.DEFAULT.zone,
        now: Long = System.currentTimeMillis(),
        date: LocalDate? = null,
    ): List<OrderWithItems> = orders
        .filter { saved -> matches(saved.order.createdAt, now, zone, date) }
        .sortedByDescending { saved -> saved.order.createdAt }

    private fun matches(
        createdAt: Long,
        now: Long,
        zone: ZoneId,
        date: LocalDate?,
    ): Boolean {
        val day = Instant.ofEpochMilli(createdAt).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (this) {
            Today -> day == today
            Week -> day in weekOf(today)
            Month -> day.year == today.year && day.month == today.month
            Date -> date != null && day == date
        }
    }

    private fun weekOf(today: LocalDate): ClosedRange<LocalDate> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return monday..monday.plusDays(6)
    }
}
