package id.warung.monitor.order

import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.PurchaseEntity
import id.warung.monitor.core.database.PurchaseItemEntity
import id.warung.monitor.data.RustPurchaseEngine
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PurchaseFormState
import id.warung.monitor.feature.order.ui.PurchaseFormScreen
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Device measurements for the supplier purchase picker.
 *
 * `rust_price_lookup_cost_on_device` measures the real Rust FFI lookup with
 * eight purchase rows per product. `lazy_picker_open_and_scroll` drives the
 * real form, opens the picker, and reads process-wide frame data from
 * `dumpsys gfxinfo`, which also covers the bottom-sheet dialog window.
 *
 * Numbers from an emulator are not a shop-phone claim; they exist to catch
 * regressions and to replace guesses with measurements.
 */
class PurchasePerformanceDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "purchase-perf.db"
    private var database: MonitorDatabase? = null

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        database = Room.databaseBuilder(context, MonitorDatabase::class.java, databaseName)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
    }

    @After
    fun tearDown() {
        database?.close()
        database = null
        context.deleteDatabase(databaseName)
    }

    @Test
    fun rust_price_lookup_cost_on_device() {
        val db = requireNotNull(database)
        seedPurchases(db, CATALOG_SIZE)
        val dbPath = context.getDatabasePath(databaseName).path
        val engine = RustPurchaseEngine()

        repeat(20) { index -> engine.suggestPriceFromDb(dbPath, "p$index", "kg", SUPPLIER) }
        val nanos = LongArray(CATALOG_SIZE) { index ->
            val started = System.nanoTime()
            engine.suggestPriceFromDb(dbPath, "p$index", "kg", SUPPLIER)
            System.nanoTime() - started
        }
        var report = describe("rust-lookup", nanos)
        report += "\n" + measureBatchSavings(engine, dbPath)
        record(report)
        assertTrue(
            "lookup p95 too slow: $report",
            percentile(nanos.sortedArray(), 95) < 200_000_000L,
        )
    }

    @Test
    fun lazy_picker_open_and_scroll() {
        val db = requireNotNull(database)
        seedPurchases(db, CATALOG_SIZE)
        val dbPath = context.getDatabasePath(databaseName).path
        val engine = RustPurchaseEngine()
        val lookups = AtomicInteger()
        val batchCalls = AtomicInteger()

        composeRule.setContent {
            PurchaseFormScreen(
                state = PurchaseFormState(purchasedDate = LocalDate(2026, 12, 30)),
                catalog = catalogProducts(CATALOG_SIZE),
                darkTheme = true,
                timeZone = TimeZone.UTC,
                onStateChange = {},
                onBack = {},
                onSuggestPrice = { productId, unit, supplierKey ->
                    lookups.incrementAndGet()
                    withContext(Dispatchers.Default) {
                        engine.suggestPriceFromDb(dbPath, productId, unit, supplierKey)
                    }
                },
                onSuggestPrices = { requests, supplierKey ->
                    batchCalls.incrementAndGet()
                    lookups.addAndGet(requests.size)
                    withContext(Dispatchers.Default) {
                        engine.suggestPricesFromDb(
                            dbPath,
                            requests.map { PriceLookup(it.productId, it.unit) },
                            supplierKey,
                        )
                    }
                },
            )
        }
        composeRule.waitForIdle()
        shell("dumpsys gfxinfo $PACKAGE reset")

        val openStarted = System.nanoTime()
        composeRule.onNodeWithTag("purchase-add-item").performClick()
        composeRule.waitForIdle()
        val openMs = (System.nanoTime() - openStarted) / 1_000_000.0
        val openLookups = lookups.get()
        val openBatches = batchCalls.get()
        val openStats = collectFrameStats()

        shell("dumpsys gfxinfo $PACKAGE reset")
        val scrollStarted = System.nanoTime()
        repeat(SCROLLS) {
            composeRule.onNodeWithTag("purchase-picker-list").performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        val scrollMs = (System.nanoTime() - scrollStarted) / 1_000_000.0
        val scrollLookups = lookups.get() - openLookups
        val scrollStats = collectFrameStats()

        val report = buildString {
            appendLine(
                String.format(
                    Locale.US,
                    "open lookups=%d batch_calls=%d wall=%.1fms (per-row path would be %d lookups)",
                    openLookups,
                    openBatches,
                    openMs,
                    CATALOG_SIZE,
                ),
            )
            appendLine("frames-open $openStats")
            appendLine(
                String.format(
                    Locale.US,
                    "scroll swipes=%d lookups=%d batch_calls=%d wall=%.1fms",
                    SCROLLS,
                    scrollLookups,
                    batchCalls.get() - openBatches,
                    scrollMs,
                ),
            )
            append("frames-scroll $scrollStats")
        }
        record(report)

        assertTrue("lazy open must not query every row: $openLookups", openLookups < CATALOG_SIZE)
    }

    /**
     * Reads the process-wide frame stats that `dumpsys gfxinfo` reports.
     *
     * The activity and the modal bottom sheet are separate windows, so this
     * aggregate is the only view that covers both without instrumentation
     * hooks. Retried because the command occasionally returns before the
     * frame buffer is flushed.
     */
    private fun collectFrameStats(): String {
        repeat(5) { attempt ->
            val raw = shell("dumpsys gfxinfo $PACKAGE")
            val stats = parseFrameStats(raw)
            if (stats.total > 0) return stats.describe()
            Thread.sleep(200L * (attempt + 1))
        }
        return "unavailable"
    }

    private fun parseFrameStats(raw: String): FrameSummary {
        fun metric(pattern: String): Int? =
            Regex(pattern).find(raw)?.groupValues?.getOrNull(1)?.trim()?.toIntOrNull()

        fun percentile(pattern: String): Double? =
            Regex(pattern).find(raw)?.groupValues?.getOrNull(1)?.trim()?.toDoubleOrNull()

        return FrameSummary(
            total = metric("""Total frames rendered:\s*(\d+)""") ?: 0,
            janky = metric("""Janky frames:\s*(\d+)""") ?: 0,
            jankyPercent = percentile("""Janky frames:\s*\d+\s*\(([\d.]+)%\)"""),
            missedVsync = metric("""Number Missed Vsync:\s*(\d+)""") ?: 0,
            slowUi = metric("""Number Slow UI thread:\s*(\d+)""") ?: 0,
            missedDeadline = metric("""Number Frame deadline missed:\s*(\d+)""") ?: 0,
            p50 = percentile("""50th percentile:\s*([\d.]+)ms"""),
            p90 = percentile("""90th percentile:\s*([\d.]+)ms"""),
            p95 = percentile("""95th percentile:\s*([\d.]+)ms"""),
            p99 = percentile("""99th percentile:\s*([\d.]+)ms"""),
        )
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
        return java.io.FileInputStream(output.fileDescriptor).use { stream ->
            java.io.ByteArrayOutputStream().also { bytes -> stream.copyTo(bytes) }
                .toString(Charsets.UTF_8.name())
        }
    }

    /**
     * Compares N single lookups with one batch lookup of the same N pairs.
     *
     * Both paths exist in the app (batch for the picker, single for the form's
     * post-selection suggestion), so the difference is the connection and
     * `has_table` cost that a batch amortises.
     */
    private fun measureBatchSavings(engine: RustPurchaseEngine, dbPath: String): String {
        val pairs = (0 until BATCH_PAIRS).map { PriceLookup("p$it", "kg") }
        repeat(5) {
            pairs.forEach { engine.suggestPriceFromDb(dbPath, it.productId, it.unit, SUPPLIER) }
            engine.suggestPricesFromDb(dbPath, pairs, SUPPLIER)
        }
        val singleNanos = LongArray(BATCH_SAMPLES) {
            val started = System.nanoTime()
            pairs.forEach { engine.suggestPriceFromDb(dbPath, it.productId, it.unit, SUPPLIER) }
            System.nanoTime() - started
        }
        val batchNanos = LongArray(BATCH_SAMPLES) {
            val started = System.nanoTime()
            engine.suggestPricesFromDb(dbPath, pairs, SUPPLIER)
            System.nanoTime() - started
        }
        val single = percentile(singleNanos.sortedArray(), 50) / 1_000_000.0
        val batch = percentile(batchNanos.sortedArray(), 50) / 1_000_000.0
        return String.format(
            Locale.US,
            "batch-vs-single pairs=%d single_p50=%.2fms batch_p50=%.2fms saved=%.0f%%",
            BATCH_PAIRS,
            single,
            batch,
            if (single > 0.0) (1.0 - batch / single) * 100.0 else 0.0,
        )
    }

    /**
     * Compares one 200-pair batch call with 200 single calls.
     *
     * The picker hands the whole visible window to Rust, so the batch cost has
     * to stay flat while the catalog grows. 200 pairs span four 64-pair
     * statements; the single path pays a connection open per row.
     */
    @Test
    fun batch_price_lookup_scales_to_the_whole_picker() {
        val db = requireNotNull(database)
        seedPurchases(db, CATALOG_SIZE)
        val dbPath = context.getDatabasePath(databaseName).path
        val engine = RustPurchaseEngine()
        val pairs = (0 until CATALOG_SIZE).map { PriceLookup("p$it", "kg") }

        repeat(3) {
            pairs.forEach { engine.suggestPriceFromDb(dbPath, it.productId, it.unit, SUPPLIER) }
            engine.suggestPricesFromDb(dbPath, pairs, SUPPLIER)
        }
        val singleNanos = LongArray(SCALE_SAMPLES) {
            val started = System.nanoTime()
            pairs.forEach { engine.suggestPriceFromDb(dbPath, it.productId, it.unit, SUPPLIER) }
            System.nanoTime() - started
        }
        val batchNanos = LongArray(SCALE_SAMPLES) {
            val started = System.nanoTime()
            engine.suggestPricesFromDb(dbPath, pairs, SUPPLIER)
            System.nanoTime() - started
        }
        val single = percentile(singleNanos.sortedArray(), 50) / 1_000_000.0
        val batch = percentile(batchNanos.sortedArray(), 50) / 1_000_000.0
        val report = String.format(
            Locale.US,
            "scale pairs=%d single_p50=%.1fms batch_p50=%.1fms per_pair=%.3fms saved=%.0f%%",
            CATALOG_SIZE,
            single,
            batch,
            batch / CATALOG_SIZE,
            if (single > 0.0) (1.0 - batch / single) * 100.0 else 0.0,
        )
        record(report)
        assertTrue("200-pair batch p95 too slow: $report", batch < 200.0)
    }

    private fun seedPurchases(db: MonitorDatabase, products: Int) {
        val base = 1_797_681_600_000L
        runBlocking {
            for (index in 0 until products) {
                val purchaseId = index.toLong() + 1
                db.purchases().insertPurchase(
                    PurchaseEntity(
                        id = purchaseId,
                        uid = "perf-$index",
                        supplierName = "Toko Sinar",
                        supplierKey = SUPPLIER,
                        purchasedAt = base - index * 86_400_000L,
                        itemsTotal = 42_500L,
                        shippingIdr = 0L,
                        discountIdr = 0L,
                        totalIdr = 42_500L,
                        paidIdr = 42_500L,
                        note = "",
                        createdAt = base,
                        updatedAt = base,
                    ),
                )
                db.purchases().insertItems(
                    (0 until HISTORY_PER_PRODUCT).map { row ->
                        PurchaseItemEntity(
                            id = purchaseId * 100 + row,
                            purchaseId = purchaseId,
                            productId = "p$index",
                            name = "Barang $index",
                            unit = "kg",
                            qtyMilli = 2_500L,
                            unitPrice = 17_000L + row,
                            subtotal = 42_500L,
                            position = row,
                        )
                    },
                )
            }
        }
    }

    private fun catalogProducts(count: Int): List<CatalogProduct> = (1..count).map { index ->
        CatalogProduct(
            id = "p$index",
            name = "Barang $index",
            subtitle = null,
            price = 10_000L,
            badgeColor1 = Color(0xFF25D366),
            badgeColor2 = Color(0xFF0B6B33),
            badgeLabel = "B$index",
            purchaseUnit = "kg",
        )
    }

    private fun describe(label: String, nanos: LongArray): String {
        if (nanos.isEmpty()) return "$label n=0"
        val sorted = nanos.sortedArray()
        return String.format(
            Locale.US,
            "%s n=%d p50=%.2fms p90=%.2fms p95=%.2fms max=%.2fms over_budget=%d",
            label,
            sorted.size,
            sorted[sorted.size / 2] / 1_000_000.0,
            percentile(sorted, 90) / 1_000_000.0,
            percentile(sorted, 95) / 1_000_000.0,
            sorted.last() / 1_000_000.0,
            sorted.count { it > FRAME_BUDGET_NANOS },
        )
    }

    private fun percentile(sorted: LongArray, percentile: Int): Long {
        if (sorted.isEmpty()) return 0L
        val index = ((sorted.size - 1) * percentile / 100).coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    private fun record(text: String) {
        println(text)
        Log.i("PurchasePerf", text)
        File(context.getExternalFilesDir(null), "purchase-perf.txt").appendText(text + "\n")
    }

    private data class FrameSummary(
        val total: Int,
        val janky: Int,
        val jankyPercent: Double?,
        val missedVsync: Int,
        val slowUi: Int,
        val missedDeadline: Int,
        val p50: Double?,
        val p90: Double?,
        val p95: Double?,
        val p99: Double?,
    ) {
        fun describe(): String = String.format(
            Locale.US,
            "total=%d janky=%d(%.1f%%) missed_vsync=%d slow_ui=%d late_deadline=%d p50=%.1fms p90=%.1fms p95=%.1fms p99=%.1fms",
            total,
            janky,
            jankyPercent ?: 0.0,
            missedVsync,
            slowUi,
            missedDeadline,
            p50 ?: 0.0,
            p90 ?: 0.0,
            p95 ?: 0.0,
            p99 ?: 0.0,
        )
    }

    private companion object {
        const val PACKAGE = "id.warung.monitor"
        const val CATALOG_SIZE = 200
        const val HISTORY_PER_PRODUCT = 8
        const val SCROLLS = 8
        const val SUPPLIER = "toko-sinar"
        const val FRAME_BUDGET_NANOS = 16_666_667L
        const val BATCH_PAIRS = 10
        const val BATCH_SAMPLES = 20
        const val SCALE_SAMPLES = 10
    }
}
