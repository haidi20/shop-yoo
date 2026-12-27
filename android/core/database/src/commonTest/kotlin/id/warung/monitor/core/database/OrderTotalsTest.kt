package id.warung.monitor.core.database

import kotlin.test.Test
import kotlin.test.assertEquals

class OrderTotalsTest {

    @Test
    fun empty_totals_start_at_zero() {
        val totals = OrderTotals()

        assertEquals(0, totals.orderCount)
        assertEquals(0L, totals.revenue)
        assertEquals(0, totals.distinctPhones)
        assertEquals(0, totals.anonymousOrders)
    }

    @Test
    fun chart_point_keeps_its_instant_and_total() {
        val point = OrderChartPoint(createdAt = 1_700_000_000_000L, grandTotal = 80_000L)

        assertEquals(1_700_000_000_000L, point.createdAt)
        assertEquals(80_000L, point.grandTotal)
    }
}
