package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderTotals
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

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
            now: Long = Clock.System.now().toEpochMilliseconds(),
            zone: TimeZone = TimeZoneSetting.DEFAULT.zone,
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
            zone: TimeZone,
        ): List<DailySales> {
            val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
            val byDay = points.groupBy { point ->
                Instant.fromEpochMilliseconds(point.createdAt).toLocalDateTime(zone).date
            }
            return (CHART_DAYS - 1 downTo 0).map { offset ->
                val day = today.minus(offset, DateTimeUnit.DAY)
                val dayPoints = byDay[day].orEmpty()
                DailySales(
                    day = "${day.day.toString().padStart(2, '0')}/" +
                        day.month.number.toString().padStart(2, '0'),
                    orderCount = dayPoints.size,
                    revenue = dayPoints.fold(0L) { total, point ->
                        saturatingAdd(total, point.grandTotal)
                    },
                )
            }
        }
    }
}
