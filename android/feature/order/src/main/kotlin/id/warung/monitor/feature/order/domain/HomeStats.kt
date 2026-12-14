package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderWithItems
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One bar of the daily chart: a day label and the orders booked that day. */
data class DailySales(
    val day: String,
    val orderCount: Int,
    val revenue: Long,
)

/**
 * Numbers shown on Home, computed once from the saved orders.
 *
 * A customer is one distinct saved phone number; orders without a phone
 * count as one customer per order so the number never undercounts walk-ins.
 */
data class HomeStats(
    val orderCount: Int = 0,
    val customerCount: Int = 0,
    val revenue: Long = 0,
    val daily: List<DailySales> = emptyList(),
) {
    companion object {
        const val CHART_DAYS: Int = 7

        fun from(
            orders: List<OrderWithItems>,
            now: Long = System.currentTimeMillis(),
            zone: ZoneId = TimeZoneSetting.DEFAULT.zone,
        ): HomeStats {
            val phones = orders.mapNotNull { saved ->
                saved.order.customerPhone.trim().ifBlank { null }?.lowercase()
            }.distinct()
            val anonymous = orders.count { it.order.customerPhone.isBlank() }
            val daily = dailySales(orders, now, zone)
            return HomeStats(
                orderCount = orders.size,
                customerCount = phones.size + anonymous,
                revenue = orders.sumOf { it.order.grandTotal },
                daily = daily,
            )
        }

        /** Orders per day for the last [CHART_DAYS] days, oldest first. */
        private fun dailySales(
            orders: List<OrderWithItems>,
            now: Long,
            zone: ZoneId,
        ): List<DailySales> {
            val formatter = DateTimeFormatter.ofPattern("dd/MM")
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            return (CHART_DAYS - 1 downTo 0).map { offset ->
                val day = today.minusDays(offset.toLong())
                val dayOrders = orders.filter { saved ->
                    Instant.ofEpochMilli(saved.order.createdAt)
                        .atZone(zone)
                        .toLocalDate() == day
                }
                DailySales(
                    day = day.format(formatter),
                    orderCount = dayOrders.size,
                    revenue = dayOrders.sumOf { it.order.grandTotal },
                )
            }
        }
    }
}
