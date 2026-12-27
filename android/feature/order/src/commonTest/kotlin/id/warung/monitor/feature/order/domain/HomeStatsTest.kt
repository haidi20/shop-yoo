package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderTotals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

class HomeStatsTest {

    private val wita = TimeZoneSetting.Wita.zone
    private val today = LocalDate(2026, 12, 15) // Tuesday
    private val now = at(today, 10)

    private fun at(
        day: LocalDate,
        hour: Int,
        minute: Int = 0,
        zone: TimeZone = wita,
    ): Long = day.atTime(hour, minute).toInstant(zone).toEpochMilliseconds()

    @Test
    fun today_window_covers_the_store_day_and_is_half_open() {
        val window = HistoryFilter.Today.window(wita, now)!!

        assertEquals(at(today, 0), window.start)
        assertEquals(at(today.plus(1, DateTimeUnit.DAY), 0), window.end)
        assertTrue(at(today, 0) in window)
        assertTrue(at(today, 23, 59) in window)
        assertEquals(false, at(today.plus(1, DateTimeUnit.DAY), 0) in window)
    }

    @Test
    fun today_window_follows_the_chosen_zone() {
        // 2026-12-14T16:30Z is 2026-12-15 00:30 in WITA, still 14 Dec in UTC.
        val instant = Instant.parse("2026-12-14T16:30:00Z").toEpochMilliseconds()
        val instantNow = Instant.parse("2026-12-15T02:00:00Z").toEpochMilliseconds()

        assertTrue(instant in HistoryFilter.Today.window(wita, instantNow)!!)
        assertEquals(
            false,
            instant in HistoryFilter.Today.window(TimeZoneSetting.Utc.zone, instantNow)!!,
        )
    }

    @Test
    fun week_window_starts_on_monday_and_ends_next_monday() {
        val monday = LocalDate(2026, 12, 14)
        val sunday = LocalDate(2026, 12, 20)
        val nextMonday = LocalDate(2026, 12, 21)
        val window = HistoryFilter.Week.window(wita, now)!!

        assertEquals(at(monday, 0), window.start)
        assertEquals(at(nextMonday, 0), window.end)
        assertTrue(at(sunday, 23, 59) in window)
        assertEquals(false, at(nextMonday, 0) in window)
    }

    @Test
    fun month_window_covers_the_calendar_month() {
        val window = HistoryFilter.Month.window(wita, now)!!

        assertEquals(at(LocalDate(2026, 12, 1), 0), window.start)
        assertEquals(at(LocalDate(2027, 1, 1), 0), window.end)
        assertEquals(false, at(LocalDate(2026, 11, 30), 23, 59) in window)
        assertTrue(at(LocalDate(2026, 12, 31), 23, 59) in window)
    }

    @Test
    fun date_filter_without_a_picked_day_has_no_window() {
        assertNull(HistoryFilter.Date.window(wita, now))
        assertNull(HistoryFilter.Date.window(wita, now, date = null))

        val picked = LocalDate(2026, 12, 10)
        val window = HistoryFilter.Date.window(wita, now, picked)!!
        assertEquals(at(picked, 0), window.start)
        assertEquals(at(picked.plus(1, DateTimeUnit.DAY), 0), window.end)
    }

    @Test
    fun empty_totals_give_zero_and_a_full_week_of_bars() {
        val stats = HomeStats.from(OrderTotals(), emptyList(), now, wita)

        assertEquals(0, stats.orderCount)
        assertEquals(0, stats.customerCount)
        assertEquals(0L, stats.revenue)
        assertEquals(HomeStats.CHART_DAYS, stats.daily.size)
    }

    @Test
    fun totals_feed_order_customer_and_revenue() {
        val stats = HomeStats.from(
            totals = OrderTotals(
                orderCount = 3,
                revenue = 35_000L,
                distinctPhones = 2,
                anonymousOrders = 1,
            ),
            chart = emptyList(),
            now = now,
            zone = wita,
        )

        assertEquals(3, stats.orderCount)
        assertEquals(3, stats.customerCount)
        assertEquals(35_000L, stats.revenue)
    }

    @Test
    fun chart_puts_points_on_their_own_day_oldest_first() {
        val chart = listOf(
            OrderChartPoint(createdAt = at(today, 9), grandTotal = 10_000L),
            OrderChartPoint(createdAt = at(today.minus(2, DateTimeUnit.DAY), 9), grandTotal = 20_000L),
        )

        val daily = HomeStats.from(
            totals = OrderTotals(orderCount = 2, revenue = 30_000L),
            chart = chart,
            now = now,
            zone = wita,
        ).daily

        assertEquals("15/12", daily.last().day)
        assertEquals(1, daily.last().orderCount)
        assertEquals(10_000L, daily.last().revenue)
        assertEquals("13/12", daily[4].day)
        assertEquals(1, daily[4].orderCount)
        assertEquals(20_000L, daily[4].revenue)
    }

    @Test
    fun an_order_near_midnight_lands_on_the_day_of_the_chosen_zone() {
        // 2026-12-14 16:30 UTC is 2026-12-15 00:30 in WITA.
        val instant = LocalDateTime(2026, 12, 14, 16, 30)
            .toInstant(TimeZone.UTC)
            .toEpochMilliseconds()
        val chart = listOf(OrderChartPoint(createdAt = instant, grandTotal = 10_000L))
        val totals = OrderTotals(orderCount = 1, revenue = 10_000L)
        val utcNow = Instant.parse("2026-12-15T10:00:00Z").toEpochMilliseconds()

        val wita = HomeStats.from(totals, chart, utcNow, wita).daily.last()
        val utc = HomeStats.from(totals, chart, utcNow, TimeZoneSetting.Utc.zone).daily
            .single { it.day == "14/12" }

        assertEquals(1, wita.orderCount)
        assertEquals(1, utc.orderCount)
    }

    @Test
    fun the_chart_only_shows_the_last_seven_days() {
        val chart = listOf(
            OrderChartPoint(at(today.minus(8, DateTimeUnit.DAY), 9), 1_000L),
            OrderChartPoint(at(today, 9), 2_000L),
        )

        val stats = HomeStats.from(
            totals = OrderTotals(orderCount = 2, revenue = 3_000L),
            chart = chart,
            now = now,
            zone = wita,
        )

        assertEquals(HomeStats.CHART_DAYS, stats.daily.size)
        assertEquals(2_000L, stats.daily.sumOf { it.revenue })
        assertEquals(1, stats.daily.sumOf { it.orderCount })
    }
}
