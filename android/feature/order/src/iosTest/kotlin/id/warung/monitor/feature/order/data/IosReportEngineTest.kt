package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.PurchaseEntity
import id.warung.monitor.core.database.PurchaseItemEntity
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PriceSuggestionMatch
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * The iOS report and purchase path against a real Room file.
 *
 * Rust resolves the window, enforces the range cap, groups by day/product, and
 * reads the file read-only; this test only proves the C-ABI bridge carries the
 * same numbers the Android engine would show for the same rows.
 */
class IosReportEngineTest {

    @Test
    fun both_tabs_count_only_orders_inside_the_window() = runBlocking<Unit> {
        val path = testDatabasePath()
        val database = MonitorDatabase.open(path)
        try {
            val engine = IosReportEngine()
            val period = ReportPeriod(
                preset = ReportPreset.Range,
                startEpochDay = 0,
                endEpochDay = 0,
                zoneId = ZONE,
                nowMillis = NOW,
            )
            val day = engine.periodBounds(period)
            val start = day.startMillis
            val dayMillis = 86_400_000L

            val first = database.orders().insertOrder(order("uid-1", start + 1_000, 15_000))
            database.orders().insertItems(
                listOf(item(first, productId = "pempek", name = "Pempek", price = 15_000, qty = 1)),
            )
            val second = database.orders().insertOrder(order("uid-2", start + 2_000, 30_000))
            database.orders().insertItems(
                listOf(item(second, productId = "pempek", name = "Pempek", price = 15_000, qty = 2)),
            )
            // Outside the window: must not be counted anywhere.
            database.orders().insertOrder(order("uid-old", start - dayMillis, 99_000))

            val bounds = engine.periodBounds(
                period.copy(startEpochDay = start / dayMillis, endEpochDay = start / dayMillis),
            )
            val result = engine.summarizeFromDbBounds(path, bounds, emptySet())

            assertEquals(2, result.transactions.orderCount, result.toString())
            assertEquals(45_000, result.transactions.revenue, result.toString())
            assertEquals(22_500, result.transactions.average, result.toString())
            assertEquals(1, result.transactions.daily.size, result.transactions.daily.toString())
            assertEquals(2, result.transactions.rows.size, result.transactions.rows.toString())
            assertEquals(3L, result.products.totalQty, result.products.toString())
            assertEquals(1, result.products.uniqueProducts, result.products.toString())
            assertEquals(45_000, result.products.revenue, result.products.toString())

            // Hiding the only product empties the Products tab but not the
            // Transactions tab: the two tabs read the same rows differently.
            val hidden = engine.summarizeFromDbBounds(path, bounds, setOf("pempek"))
            assertEquals(0, hidden.products.uniqueProducts, hidden.products.toString())
            assertEquals(2, hidden.transactions.orderCount, hidden.transactions.toString())
        } finally {
            database.close()
            removeDatabase(path)
        }
    }

    @Test
    fun a_cancelled_read_reports_cancelled_not_an_empty_period() = runBlocking<Unit> {
        val path = testDatabasePath()
        val database = MonitorDatabase.open(path)
        try {
            val engine = IosReportEngine()
            val start = NOW
            database.orders().insertOrder(order("uid-1", start, 15_000))
            val handle = engine.newCancelHandle()
            handle.cancel()

            val failure = runCatching {
                engine.summarizeFromDbBoundsCancellable(
                    path,
                    id.warung.monitor.feature.order.domain.PeriodBounds(
                        startMillis = start - 1,
                        endMillis = start + 1,
                        zoneId = ZONE,
                    ),
                    emptySet(),
                    handle,
                )
            }.exceptionOrNull()

            assertNotNull(failure, "a cancelled read must throw")
            assertEquals(
                "Perhitungan laporan dibatalkan",
                failure.message,
                failure.toString(),
            )
        } finally {
            database.close()
            removeDatabase(path)
        }
    }

    @Test
    fun a_range_longer_than_a_year_is_refused() = runBlocking<Unit> {
        val path = testDatabasePath()
        val database = MonitorDatabase.open(path)
        try {
            // Room creates the file on the first query, so the file must exist
            // before the reader can reach its range check.
            database.orders().insertOrder(order("uid-any", NOW, 1_000))
            val engine = IosReportEngine()
            val failure = runCatching {
                engine.summarizeFromDbBounds(
                    path,
                    id.warung.monitor.feature.order.domain.PeriodBounds(
                        startMillis = 0,
                        endMillis = NOW,
                        zoneId = ZONE,
                    ),
                    emptySet(),
                )
            }.exceptionOrNull()
            assertEquals(
                "Rentang terlalu panjang, perkecil rentangnya",
                failure?.message,
                failure.toString(),
            )
        } finally {
            database.close()
            removeDatabase(path)
        }
    }

    @Test
    fun the_purchase_summary_and_price_lookup_read_the_purchase_tables() = runBlocking<Unit> {
        val path = testDatabasePath()
        val database = MonitorDatabase.open(path)
        try {
            val engine = IosReportEngine()
            database.purchases().insertPurchase(
                PurchaseEntity(
                    uid = "purchase-1",
                    supplierName = "Toko A",
                    supplierKey = "toko a",
                    purchasedAt = NOW - 1_000,
                    itemsTotal = 50_000,
                    shippingIdr = 0,
                    discountIdr = 0,
                    totalIdr = 50_000,
                    paidIdr = 20_000,
                    note = "",
                    createdAt = NOW - 1_000,
                    updatedAt = NOW - 1_000,
                    updatedBy = "ios",
                ),
            )
            val purchaseId = database.purchases().all().first().purchase.id
            database.purchases().insertItems(
                listOf(
                    PurchaseItemEntity(
                        purchaseId = purchaseId,
                        productId = "pempek",
                        name = "Pempek",
                        unit = "kg",
                        qtyMilli = 2_000,
                        unitPrice = 25_000,
                        subtotal = 50_000,
                        position = 0,
                    ),
                ),
            )

            val period = ReportPeriod(
                preset = ReportPreset.Today,
                zoneId = ZONE,
                nowMillis = NOW,
            )
            val summary = engine.summarizeFromDb(path, period)
            assertEquals(1, summary.purchaseCount, summary.toString())
            assertEquals(50_000, summary.totalSpend, summary.toString())
            assertEquals(20_000, summary.totalPaid, summary.toString())
            assertEquals(30_000, summary.outstanding, summary.toString())

            val suggestions = engine.suggestPricesFromDb(
                path,
                listOf(PriceLookup("pempek", "kg"), PriceLookup("tidak-ada", "kg")),
                "toko a",
            )
            assertEquals(2, suggestions.size, suggestions.toString())
            val found = assertNotNull(suggestions[0], suggestions.toString())
            assertEquals(25_000, found.priceIdr, found.toString())
            assertEquals("Toko A", found.supplierName, found.toString())
            assertEquals(PriceSuggestionMatch.SameSupplier, found.matchKind, found.toString())
            assertNull(suggestions[1], suggestions.toString())
        } finally {
            database.close()
            removeDatabase(path)
        }
    }

    private fun order(uid: String, createdAt: Long, total: Long) = OrderEntity(
        uid = uid,
        customerName = "",
        customerPhone = "",
        dateText = "31/12/2026",
        mode = "Dine-in",
        paymentMethod = "Tunai",
        instructions = "",
        discountIdr = "0",
        shippingIdr = "0",
        taxPercent = "0",
        customChargeAmount = "0",
        customChargeDesc = "",
        grandTotal = total,
        createdAt = createdAt,
        updatedAt = createdAt,
        updatedBy = "ios",
    )

    private fun item(
        orderId: Long,
        productId: String,
        name: String,
        price: Long,
        qty: Int,
    ) = OrderItemEntity(
        orderId = orderId,
        productId = productId,
        name = name,
        subtitle = null,
        price = price,
        qty = qty,
        badgeLabel = "PB",
        position = 0,
    )

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-report-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            platform.Foundation.NSFileManager.defaultManager
                .removeItemAtPath(path + suffix, error = null)
        }
    }

    private companion object {
        const val ZONE = "Asia/Makassar"
        const val NOW = 1_797_600_000_000L
    }
}
