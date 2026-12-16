package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderWithItems
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStatsTest {

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 15)
    private val now = today.atStartOfDay(zone).toInstant().toEpochMilli() + 60_000L

    private fun order(
        id: Long,
        phone: String,
        total: Long,
        day: LocalDate = today,
    ) = OrderWithItems(
        order = OrderEntity(
            id = id,
            customerName = "Pelanggan $id",
            customerPhone = phone,
            dateText = "15 Desember 2026",
            mode = "CatalogOrder",
            paymentMethod = "QRIS",
            instructions = "",
            discountPercent = "",
            shippingIdr = "",
            taxPercent = "",
            customChargeAmount = "",
            customChargeDesc = "",
            grandTotal = total,
            createdAt = day.atStartOfDay(zone).toInstant().toEpochMilli() + id,
            updatedAt = day.atStartOfDay(zone).toInstant().toEpochMilli() + id,
        ),
        items = emptyList(),
    )

    @Test
    fun filters_use_the_store_zone_and_newest_first_order() {
        val today = LocalDate.of(2026, 12, 15) // Tuesday
        val now = today.atTime(10, 0).atZone(TimeZoneSetting.Wita.zone).toInstant().toEpochMilli()
        fun at(day: LocalDate, hour: Int) = OrderWithItems(
            order = OrderEntity(
                id = day.dayOfMonth.toLong() * 100 + hour,
                customerName = "Pelanggan",
                customerPhone = "",
                dateText = "",
                mode = "CatalogOrder",
                paymentMethod = "",
                instructions = "",
                discountPercent = "",
                shippingIdr = "",
                taxPercent = "",
                customChargeAmount = "",
                customChargeDesc = "",
                grandTotal = 1_000,
                createdAt = day.atTime(hour, 0).atZone(TimeZoneSetting.Wita.zone)
                    .toInstant().toEpochMilli(),
                updatedAt = day.atTime(hour, 0).atZone(TimeZoneSetting.Wita.zone)
                    .toInstant().toEpochMilli(),
            ),
            items = emptyList(),
        )
        val orders = listOf(
            at(LocalDate.of(2026, 12, 10), 9),
            at(LocalDate.of(2026, 12, 14), 8),
            at(LocalDate.of(2026, 12, 15), 7),
            at(LocalDate.of(2026, 12, 15), 9),
            at(LocalDate.of(2026, 11, 30), 12),
        )
        val zone = TimeZoneSetting.Wita.zone

        assertEquals(listOf(1509L, 1507L), HistoryFilter.Today.apply(orders, zone, now).map { it.order.id })
        assertEquals(
            listOf(1509L, 1507L, 1408L),
            HistoryFilter.Week.apply(orders, zone, now).map { it.order.id },
        )
        assertEquals(
            listOf(1509L, 1507L, 1408L, 1009L),
            HistoryFilter.Month.apply(orders, zone, now).map { it.order.id },
        )
        // The date filter with no date picked matches nothing.
        assertEquals(0, HistoryFilter.Date.apply(orders, zone, now).size)
        assertEquals(
            listOf(1509L, 1507L),
            HistoryFilter.Date.apply(orders, zone, now, LocalDate.of(2026, 12, 15))
                .map { it.order.id },
        )
    }

    @Test
    fun a_utc_instant_just_before_midnight_utc_is_tomorrow_in_wita() {
        // 2026-12-14T16:30Z is 2026-12-15 00:30 WITA.
        val lateUtc = OrderWithItems(
            order = OrderEntity(
                id = 1,
                customerName = "",
                customerPhone = "",
                dateText = "",
                mode = "CatalogOrder",
                paymentMethod = "",
                instructions = "",
                discountPercent = "",
                shippingIdr = "",
                taxPercent = "",
                customChargeAmount = "",
                customChargeDesc = "",
                grandTotal = 1_000,
                createdAt = java.time.Instant.parse("2026-12-14T16:30:00Z").toEpochMilli(),
                updatedAt = java.time.Instant.parse("2026-12-14T16:30:00Z").toEpochMilli(),
            ),
            items = emptyList(),
        )
        val now = java.time.Instant.parse("2026-12-15T02:00:00Z").toEpochMilli()

        assertEquals(1, HistoryFilter.Today.apply(listOf(lateUtc), TimeZoneSetting.Wita.zone, now).size)
        assertEquals(0, HistoryFilter.Today.apply(listOf(lateUtc), TimeZoneSetting.Utc.zone, now).size)
    }

    @Test
    fun empty_history_gives_zero_totals_and_a_full_week_of_bars() {
        val stats = HomeStats.from(emptyList(), now, TimeZoneSetting.Wita.zone)
        assertEquals(0, stats.orderCount)
        assertEquals(0, stats.customerCount)
        assertEquals(0L, stats.revenue)
        assertEquals(HomeStats.CHART_DAYS, stats.daily.size)
    }

    @Test
    fun totals_count_orders_revenue_and_distinct_customers() {
        val orders = listOf(
            order(1, "628111", 10_000),
            order(2, "628111", 20_000),
            order(3, "628222", 5_000),
        )

        val stats = HomeStats.from(orders, now, TimeZoneSetting.Wita.zone)
        assertEquals(3, stats.orderCount)
        assertEquals(2, stats.customerCount)
        assertEquals(35_000L, stats.revenue)
    }

    @Test
    fun orders_without_phone_each_count_as_one_customer() {
        val stats = HomeStats.from(
            listOf(order(1, "", 1_000), order(2, "", 2_000)),
            now,
            TimeZoneSetting.Wita.zone,
        )
        assertEquals(2, stats.customerCount)
    }

    @Test
    fun chart_puts_orders_on_their_own_day_oldest_first() {
        val orders = listOf(
            order(1, "628111", 10_000, today),
            order(2, "628111", 20_000, today.minusDays(2)),
        )

        val daily = HomeStats.from(orders, now, TimeZoneSetting.Wita.zone).daily
        assertEquals("15/12", daily.last().day)
        assertEquals(1, daily.last().orderCount)
        assertEquals("13/12", daily[4].day)
        assertEquals(1, daily[4].orderCount)
        assertEquals(20_000L, daily[4].revenue)
    }

    @Test
    fun an_order_near_midnight_lands_on_the_day_of_the_chosen_zone() {
        // 2026-12-14 16:30 UTC is 2026-12-15 00:30 in WITA.
        val instant = ZonedDateTime.of(
            2026,
            12,
            14,
            16,
            30,
            0,
            0,
            ZoneOffset.UTC,
        ).toInstant().toEpochMilli()
        val base = order(1, "628111", 10_000, today)
        val orders = listOf(base.copy(order = base.order.copy(createdAt = instant)))

        val wita = HomeStats.from(orders, now, TimeZoneSetting.Wita.zone).daily.last()
        val utc = HomeStats.from(orders, now, TimeZoneSetting.Utc.zone).daily
            .single { it.day == "14/12" }

        assertEquals(1, wita.orderCount)
        assertEquals(1, utc.orderCount)
    }

    @Test
    fun the_week_starts_on_monday_in_the_store_zone() {
        val monday = LocalDate.of(2026, 12, 14)
        val sunday = LocalDate.of(2026, 12, 20)
        val nextMonday = LocalDate.of(2026, 12, 21)
        val now = monday.atTime(10, 0).atZone(TimeZoneSetting.Wita.zone).toInstant().toEpochMilli()
        val orders = listOf(
            order(1, "", 1_000, sunday),
            order(2, "", 2_000, monday),
            order(3, "", 3_000, nextMonday),
        )

        val ids = HistoryFilter.Week.apply(orders, TimeZoneSetting.Wita.zone, now)
            .map { it.order.id }

        assertEquals(listOf(1L, 2L), ids)
    }

    @Test
    fun the_month_filter_drops_the_same_day_of_another_month() {
        val now = LocalDate.of(2026, 12, 15)
            .atTime(10, 0).atZone(TimeZoneSetting.Wita.zone).toInstant().toEpochMilli()
        val orders = listOf(
            order(1, "", 1_000, LocalDate.of(2026, 12, 1)),
            order(2, "", 2_000, LocalDate.of(2026, 11, 30)),
            order(3, "", 3_000, LocalDate.of(2025, 12, 15)),
        )

        val ids = HistoryFilter.Month.apply(orders, TimeZoneSetting.Wita.zone, now)
            .map { it.order.id }

        assertEquals(listOf(1L), ids)
    }

    @Test
    fun filters_sort_newest_first_even_when_input_is_unsorted() {
        val base = order(1, "", 1_000)
        val older = base.copy(order = base.order.copy(id = 10, createdAt = 1_000))
        val newer = base.copy(order = base.order.copy(id = 20, createdAt = 2_000))

        // Both orders share the same day, so Today keeps them and only the
        // sort order is under test.
        val ids = HistoryFilter.Today.apply(listOf(older, newer), now = 2_000)
            .map { it.order.id }

        assertEquals(listOf(20L, 10L), ids)
    }

    @Test
    fun a_phone_is_one_customer_whatever_its_case_or_spaces() {
        val stats = HomeStats.from(
            listOf(
                order(1, "628111", 1_000),
                order(2, " 628111 ", 1_000),
                order(3, "628222", 1_000),
            ),
            now,
            TimeZoneSetting.Wita.zone,
        )

        assertEquals(2, stats.customerCount)
    }

    @Test
    fun the_chart_only_shows_the_last_seven_days() {
        val stats = HomeStats.from(
            listOf(
                order(1, "", 1_000, today.minusDays(8)),
                order(2, "", 2_000, today),
            ),
            now,
            TimeZoneSetting.Wita.zone,
        )

        assertEquals(HomeStats.CHART_DAYS, stats.daily.size)
        assertEquals(2_000L, stats.daily.sumOf { it.revenue })
        assertEquals(1, stats.daily.sumOf { it.orderCount })
    }
}
