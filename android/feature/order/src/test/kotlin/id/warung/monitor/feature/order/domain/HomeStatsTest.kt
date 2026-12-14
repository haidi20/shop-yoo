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
}
