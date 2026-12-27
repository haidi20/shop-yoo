package id.warung.monitor.core.database

/** Aggregate totals for the Home cards, computed in SQLite. */
data class OrderTotals(
    val orderCount: Int = 0,
    val revenue: Long = 0,
    val distinctPhones: Int = 0,
    val anonymousOrders: Int = 0,
)

/** One order's contribution to the 7-day chart, inside the requested range. */
data class OrderChartPoint(
    val createdAt: Long,
    val grandTotal: Long,
)
