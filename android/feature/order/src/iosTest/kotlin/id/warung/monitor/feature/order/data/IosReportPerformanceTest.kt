package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.open
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * Opening the database and reading one year of orders on the simulator.
 *
 * The numbers are printed, not asserted against a hardware baseline: the
 * simulator runs on a desk CPU and says nothing about an iPhone. What the test
 * does enforce is that a year of realistic rows finishes at all and that the
 * answer is right, so a page-budget or window regression shows up as a failure
 * instead of a slow screen nobody measured.
 */
class IosReportPerformanceTest {

    @Test
    fun one_year_of_orders_opens_and_summarizes() = runBlocking {
        val path = testDatabasePath()
        val seedStart = TimeSource.Monotonic.markNow()
        val database = MonitorDatabase.open(path)
        try {
            // 12 months × 31 days × 8 orders = 2 976 orders, two lines each:
            // a busy warung year, small enough to seed in a test.
            var created = NOW - DAY * 364
            repeat(ORDERS) { index ->
                val orderId = database.orders().insertOrder(
                    OrderEntity(
                        uid = "perf-$index",
                        customerName = "Pelanggan $index",
                        customerPhone = "",
                        dateText = "31/12/2026",
                        mode = "Dine-in",
                        paymentMethod = if (index % 2 == 0) "Tunai" else "QRIS",
                        instructions = "",
                        discountIdr = "0",
                        shippingIdr = "0",
                        taxPercent = "0",
                        customChargeAmount = "0",
                        customChargeDesc = "",
                        grandTotal = 20_000,
                        createdAt = created,
                        updatedAt = created,
                        updatedBy = "ios",
                    ),
                )
                database.orders().insertItems(
                    listOf(
                        OrderItemEntity(
                            orderId = orderId,
                            productId = "pempek",
                            name = "Pempek",
                            subtitle = null,
                            price = 10_000,
                            qty = 1,
                            badgeLabel = "PB",
                            position = 0,
                        ),
                        OrderItemEntity(
                            orderId = orderId,
                            productId = "es-teh",
                            name = "Es teh",
                            subtitle = null,
                            price = 10_000,
                            qty = 1,
                            badgeLabel = "ET",
                            position = 1,
                        ),
                    ),
                )
                created += (DAY * 364) / ORDERS
            }
        } finally {
            database.close()
        }
        val seeded = seedStart.elapsedNow()

        val openStart = TimeSource.Monotonic.markNow()
        val reopened = MonitorDatabase.open(path)
        val opened = openStart.elapsedNow()
        try {
            assertEquals(ORDERS.toLong(), reopened.orders().all().size.toLong())
        } finally {
            reopened.close()
        }

        val readStart = TimeSource.Monotonic.markNow()
        val result = IosReportEngine().summarizeFromDbBounds(
            path,
            id.warung.monitor.feature.order.domain.PeriodBounds(
                startMillis = NOW - DAY * 365,
                endMillis = NOW + DAY,
                zoneId = "Asia/Makassar",
            ),
            emptySet(),
        )
        val read = readStart.elapsedNow()

        println(
            "SHOPYOO_IOS_PERF orders=$ORDERS seed_ms=${seeded.inWholeMilliseconds} " +
                "open_ms=${opened.inWholeMilliseconds} " +
                "report_ms=${read.inWholeMilliseconds} scanned=${result.scannedOrders}",
        )
        assertEquals(ORDERS, result.transactions.orderCount, result.toString())
        assertEquals(2 * ORDERS.toLong(), result.products.totalQty, result.toString())
        assertEquals(2, result.products.uniqueProducts, result.toString())
        assertEquals(ORDERS.toLong(), result.scannedOrders, result.toString())
        // A year of 3 000 orders must not take minutes on a desk CPU; this is a
        // guard against an accidental per-order FFI round trip, not a target.
        assertTrue(
            read.inWholeSeconds < 30,
            "reading a year took ${read.inWholeSeconds}s: ${result.scannedOrders} rows",
        )
        removeDatabase(path)
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-perf-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            platform.Foundation.NSFileManager.defaultManager
                .removeItemAtPath(path + suffix, error = null)
        }
    }

    private companion object {
        const val ORDERS = 2_976
        const val DAY = 86_400_000L
        const val NOW = 1_797_600_000_000L
    }
}
