package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderTotals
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
 * Numbers shown on Home, built from SQL aggregates instead of a full order list.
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
            totals: OrderTotals,
            chart: List<OrderChartPoint>,
            now: Long = System.currentTimeMillis(),
            zone: ZoneId = TimeZoneSetting.DEFAULT.zone,
        ): HomeStats = HomeStats(
            orderCount = totals.orderCount,
            customerCount = totals.distinctPhones + totals.anonymousOrders,
            revenue = totals.revenue,
            daily = dailySales(chart, now, zone),
        )

        /** Points per day for the last [CHART_DAYS] days, oldest first. */
        private fun dailySales(
            points: List<OrderChartPoint>,
            now: Long,
            zone: ZoneId,
        ): List<DailySales> {
            val formatter = DateTimeFormatter.ofPattern("dd/MM")
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val byDay = points.groupBy { point ->
                Instant.ofEpochMilli(point.createdAt).atZone(zone).toLocalDate()
            }
            return (CHART_DAYS - 1 downTo 0).map { offset ->
                val day = today.minusDays(offset.toLong())
                val dayPoints = byDay[day].orEmpty()
                DailySales(
                    day = day.format(formatter),
                    orderCount = dayPoints.size,
                    revenue = dayPoints.sumOf { it.grandTotal },
                )
            }
        }
    }
}
