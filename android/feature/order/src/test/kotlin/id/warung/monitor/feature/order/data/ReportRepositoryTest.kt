package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportOrderInput
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Engine double that records what reached it; no FFI or Rust is loaded. */
private class RecordingReportEngine : ReportEngine {
    var lastOrders: List<ReportOrderInput> = emptyList()

    override fun periodBounds(period: ReportPeriod): PeriodBounds =
        PeriodBounds(startMillis = 0, endMillis = Long.MAX_VALUE)

    override fun summarizeTransactions(
        period: ReportPeriod,
        orders: List<ReportOrderInput>,
    ): TransactionReport = TransactionReport(0, 0, 0, emptyList(), emptyList())

    override fun summarizeFromDb(
        dbPath: String,
        period: ReportPeriod,
        hiddenProductIds: Set<String>,
    ): ReportResult {
        lastDbPath = dbPath
        lastHidden = hiddenProductIds
        return ReportResult(
            transactions = TransactionReport(0, 0, 0, emptyList(), emptyList()),
            products = ProductReport(0, 0, 0, emptyList()),
            scannedOrders = 0,
        )
    }

    var lastDbPath: String? = null
    var lastHidden: Set<String> = emptySet()
    var lastBounds: PeriodBounds? = null

    override fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
    ): ReportResult {
        lastDbPath = dbPath
        lastHidden = hiddenProductIds
        lastBounds = bounds
        return ReportResult(
            transactions = TransactionReport(0, 0, 0, emptyList(), emptyList()),
            products = ProductReport(0, 0, 0, emptyList()),
            scannedOrders = 0,
        )
    }

    override fun summarizeProducts(
        period: ReportPeriod,
        orders: List<ReportOrderInput>,
    ): ProductReport {
        lastOrders = orders
        return ProductReport(0, 0, 0, emptyList())
    }
}

class ReportRepositoryTest {

    private val period = ReportPeriod(
        preset = id.warung.monitor.feature.order.domain.ReportPreset.Today,
        zoneId = "Asia/Makassar",
        nowMillis = 1_797_681_600_000,
    )

    private fun order(vararg productIds: String): OrderWithItems = OrderWithItems(
        order = OrderEntity(
            id = 1,
            customerName = "Bu Ani",
            customerPhone = "",
            dateText = "19/12/2026",
            mode = "CatalogOrder",
            paymentMethod = "Tunai",
            instructions = "",
            discountIdr = "",
            shippingIdr = "",
            taxPercent = "",
            customChargeAmount = "",
            customChargeDesc = "",
            grandTotal = 90_000,
            createdAt = 1_797_681_600_000,
            updatedAt = 1_797_681_600_000,
        ),
        items = productIds.mapIndexed { index, productId ->
            OrderItemEntity(
                id = index.toLong() + 1,
                orderId = 1,
                productId = productId,
                name = "Produk $productId",
                subtitle = null,
                price = 10_000,
                qty = 1,
                badgeLabel = "P",
                position = index,
            )
        },
    )

    @Test
    fun hidden_catalog_products_are_marked_but_unknown_ids_stay_visible() = runTest {
        val engine = RecordingReportEngine()
        val repository = ReportRepository(engine)

        repository.products(
            orders = listOf(order("cat_1", "cat_2", "custom_9")),
            period = period,
            hiddenProductIds = setOf("cat_2"),
        )

        val items = engine.lastOrders.single().items
        assertEquals(listOf(true, false, true), items.map { it.visible })
    }

    @Test
    fun the_database_path_reaches_the_engine_with_hidden_ids() = runTest {
        val engine = RecordingReportEngine()
        val repository = ReportRepository(engine)

        repository.summarizeFromDb("/data/monitor.db", period, setOf("cat_2"))

        assertEquals("/data/monitor.db", engine.lastDbPath)
        assertEquals(setOf("cat_2"), engine.lastHidden)
    }

    @Test
    fun the_window_decided_by_kotlin_reaches_the_engine_unchanged() = runTest {
        val engine = RecordingReportEngine()
        val repository = ReportRepository(engine)
        val bounds = PeriodBounds(startMillis = 10, endMillis = 20, zoneId = "Asia/Makassar")

        repository.summarizeFromDbBounds("/data/monitor.db", bounds, setOf("cat_2"))

        assertEquals(bounds, engine.lastBounds)
    }
}
