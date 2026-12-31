package id.warung.monitor.feature.order.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PriceSuggestionMatch
import id.warung.monitor.feature.order.domain.ReportPreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * Report parity on the shared fixture Android and iOS must agree on.
 *
 * The rows come from `testdata/parity/room19_parity.sql`, the same file
 * `report-ffi`'s `report_parity` test seeds, and the expected numbers are the
 * goldens written there. Android reaches Rust through UniFFI; this side only
 * has the JSON C ABI, so a broken bridge shows up here as a wrong number
 * instead of a compile error. The field names and mapping are also pinned by
 * `report_parity`, which compares the JSON to the engine struct.
 */
class IosReportParityTest {

    @Test
    fun the_shared_fixture_summarizes_to_the_same_goldens_as_android() = runBlocking {
        val path = seededDatabase()
        try {
            val engine = IosReportEngine()
            val bounds = PeriodBounds(startMillis = START, endMillis = END, zoneId = ZONE)
            val result = engine.summarizeFromDbBounds(path, bounds, emptySet())

            assertEquals(3, result.transactions.orderCount, result.toString())
            assertEquals(65_000, result.transactions.revenue, result.toString())
            assertEquals(21_666, result.transactions.average, result.toString())
            assertEquals(1, result.transactions.daily.size, result.toString())
            assertEquals("2026-12-19", result.transactions.daily[0].date)
            assertEquals(3, result.transactions.daily[0].orderCount)
            assertEquals(65_000, result.transactions.daily[0].revenue)
            assertEquals(3L, result.scannedOrders, result.toString())

            // Newest first; the 1 ms-before and exact-end orders stay out.
            assertEquals(listOf(3L, 2L, 1L), result.transactions.rows.map { it.id })
            assertEquals(listOf("Budi", "", "Ani"), result.transactions.rows.map { it.customerName })
            assertEquals(
                listOf("Tunai", "QRIS", "Tunai"),
                result.transactions.rows.map { it.paymentMethod },
            )
            assertEquals(listOf(20_000L, 30_000L, 15_000L), result.transactions.rows.map { it.grandTotal })
            assertEquals(listOf(3, 3, 3), result.transactions.rows.map { it.itemCount })

            assertEquals(9L, result.products.totalQty, result.toString())
            assertEquals(57_000, result.products.revenue, result.toString())
            assertEquals(3, result.products.uniqueProducts, result.toString())
            assertEquals(
                listOf("id:pempek", "id:sembunyi", "id:es-teh"),
                result.products.rows.map { it.key },
            )
            assertEquals(listOf(6L, 2L, 1L), result.products.rows.map { it.qty })
            assertEquals(listOf(35_000L, 18_000L, 4_000L), result.products.rows.map { it.revenue })
            assertEquals("PB", result.products.rows[0].badgeLabel)
        } finally {
            removeDatabase(path)
        }
    }

    @Test
    fun hidden_products_leave_the_transactions_tab_alone() = runBlocking {
        val path = seededDatabase()
        try {
            val engine = IosReportEngine()
            val bounds = PeriodBounds(startMillis = START, endMillis = END, zoneId = ZONE)
            val visible = engine.summarizeFromDbBounds(path, bounds, emptySet())
            val hidden = engine.summarizeFromDbBounds(path, bounds, setOf("sembunyi"))

            assertEquals(2, hidden.products.uniqueProducts, hidden.toString())
            assertEquals(7L, hidden.products.totalQty, hidden.toString())
            assertEquals(39_000, hidden.products.revenue, hidden.toString())
            assertEquals(
                listOf("id:pempek", "id:es-teh"),
                hidden.products.rows.map { it.key },
            )
            assertEquals(visible.transactions, hidden.transactions)
        } finally {
            removeDatabase(path)
        }
    }

    @Test
    fun purchases_and_price_lookup_use_the_same_rows() = runBlocking {
        val path = seededDatabase()
        try {
            val engine = IosReportEngine()
            val period = period()
            val summary = engine.summarizeFromDb(path, period)
            assertEquals(2, summary.purchaseCount, summary.toString())
            assertEquals(80_000, summary.totalSpend, summary.toString())
            assertEquals(50_000, summary.totalPaid, summary.toString())
            assertEquals(33_000, summary.outstanding, summary.toString())
            assertEquals(1, summary.daily.size, summary.toString())
            assertEquals("2026-12-19", summary.daily[0].date)
            assertEquals(2, summary.daily[0].purchaseCount)
            assertEquals(80_000, summary.daily[0].spend)

            val suggestions = engine.suggestPricesFromDb(
                path,
                listOf(
                    PriceLookup("pempek", "kg"),
                    PriceLookup("pempek", "pcs"),
                    PriceLookup("tidak-ada", "kg"),
                ),
                "toko a",
            )
            assertEquals(3, suggestions.size, suggestions.toString())
            val kilograms = assertNotNull(suggestions[0], suggestions.toString())
            assertEquals(25_000, kilograms.priceIdr, kilograms.toString())
            assertEquals("Toko A", kilograms.supplierName, kilograms.toString())
            assertEquals(PriceSuggestionMatch.SameSupplier, kilograms.matchKind)
            val pieces = assertNotNull(suggestions[1], suggestions.toString())
            assertEquals(15_000, pieces.priceIdr, pieces.toString())
            assertEquals("Toko B", pieces.supplierName, pieces.toString())
            assertEquals(PriceSuggestionMatch.OtherSupplier, pieces.matchKind)
            assertEquals(null, suggestions[2])
        } finally {
            removeDatabase(path)
        }
    }

    @Test
    fun the_offset_window_is_exclusive_on_both_sides() = runBlocking {
        val path = seededDatabase()
        try {
            val engine = IosReportEngine()
            // One millisecond in, one millisecond out: the fixture places
            // orders exactly on the two edges, so this fails if either bound
            // is read inclusively.
            val inside = engine.summarizeFromDbBounds(
                path,
                PeriodBounds(START + 1, END - 1, ZONE),
                emptySet(),
            )
            assertEquals(3, inside.transactions.orderCount, inside.toString())
            // Half-open on both ends: the 1 ms-before order belongs to the
            // window that ends at START, and the exact-END order belongs to
            // the window that starts at END.
            val before = engine.summarizeFromDbBounds(
                path,
                PeriodBounds(START - 1, START, ZONE),
                emptySet(),
            )
            assertEquals(1, before.transactions.orderCount, before.toString())
            assertEquals(listOf("Lama"), before.transactions.rows.map { it.customerName })
            val after = engine.summarizeFromDbBounds(
                path,
                PeriodBounds(END, END + 1, ZONE),
                emptySet(),
            )
            assertEquals(1, after.transactions.orderCount, after.toString())
            assertEquals(listOf(111_000L), after.transactions.rows.map { it.grandTotal })
        } finally {
            removeDatabase(path)
        }
    }

    private fun period() = id.warung.monitor.feature.order.domain.ReportPeriod(
        preset = ReportPreset.Range,
        startEpochDay = EPOCH_DAY,
        endEpochDay = EPOCH_DAY,
        zoneId = ZONE,
        nowMillis = NOW,
    )

    @OptIn(ExperimentalForeignApi::class)
    private suspend fun seededDatabase(): String {
        val path = "${NSTemporaryDirectory()}parity-${NSUUID().UUIDString}.db"
        // Room only creates its tables on the first query, so ask for one
        // row before the shared SQL fills the exact rows Rust's parity test
        // uses.
        val room = MonitorDatabase.open(path)
        try {
            room.orders().all()
        } finally {
            room.close()
        }
        val connection = BundledSQLiteDriver().open(path)
        try {
            parityFixtureSql
                .lineSequence()
                .filterNot { it.trimStart().startsWith("--") }
                .joinToString("\n")
                .split(';')
                .forEach { statement ->
                    val sql = statement.trim()
                    if (sql.isNotEmpty()) connection.execSQL(sql)
                }
        } finally {
            connection.close()
        }
        return path
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            platform.Foundation.NSFileManager.defaultManager
                .removeItemAtPath(path + suffix, error = null)
        }
    }

    private companion object {
        const val ZONE = "Asia/Makassar"
        const val START = 1_797_609_600_000L
        const val END = 1_797_696_000_000L
        const val EPOCH_DAY = 20_806L
        const val NOW = 1_797_630_000_000L

    }
}
