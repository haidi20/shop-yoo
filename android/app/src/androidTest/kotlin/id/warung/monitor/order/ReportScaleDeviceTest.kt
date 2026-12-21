package id.warung.monitor.order

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import id.warung.monitor.core.PeriodBounds
import id.warung.monitor.core.ReportCancelToken
import id.warung.monitor.core.summarizeFromDbBoundsCancellable
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scale run of the Rust report reader on a device, with the numbers printed.
 *
 * The host tests in `report-engine/tests/scale.rs` prove the algorithmic side:
 * one page in flight, flat heap, CPU per order. They cannot prove that the
 * *process* RSS the OS sees stays under 500 MB, because SQLite page cache,
 * the FFI marshalling and the Android allocator are outside the Rust heap. This
 * test measures `/proc/self/status` around the real FFI call, so the claim
 * "a report of any size stays under 500 MB" is checked where it matters.
 *
 * It is deliberately small enough to finish on an emulator: 1e9 rows cannot be
 * stored on a phone (hundreds of GB), so the device run proves the reader's
 * bounded memory on a fixture of [ORDERS] orders while the host test proves the
 * same loop over 1e9 generated pages. Both numbers go into
 * `docs/report-rust-db-test-plan.md` §11.
 *
 * Run alone, because VmHWM is process-wide:
 *
 * ```powershell
 * .\gradlew.bat :app:connectedDebugAndroidTest `
 *   -Pandroid.testInstrumentationRunnerArguments.class=id.warung.monitor.order.ReportScaleDeviceTest
 * ```
 *
 * Override the fixture with `-Pandroid.testInstrumentationRunnerArguments.scaleOrders=500000`.
 */
class ReportScaleDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Orders inserted; 3 item lines each, matching the shop's real shape. */
    private val orders: Int = InstrumentationRegistry.getArguments()
        .getString("scaleOrders")
        ?.toIntOrNull()
        ?: 100_000

    private val products = 200
    private val itemsPerOrder = 3

    /** Hard ceiling for this test; the product budget is 500 MB on a 4 GB phone. */
    private val capMb = 500

    private val clock: Long = System.currentTimeMillis()
    private val dayMs = 86_400_000L
    private val zoneId = "Asia/Makassar"

    @Test
    fun report_reader_stays_under_500_mb_and_reports_cpu() {
        val database = File(context.filesDir, "report-scale-device.sqlite")
        listOf("", "-wal", "-shm").forEach { suffix ->
            File(database.path + suffix).delete()
        }
        buildFixture(database)

        val bounds = PeriodBounds(
            startMillis = clock - 365 * dayMs,
            endMillis = clock,
            zoneId = zoneId,
        )

        // Warm-up is a separate measurement: the first run pays the page-cache
        // misses, the second is the steady state a user sees after a filter
        // change. Both are reported; the assertion uses the worst of the two.
        val cold = measure(bounds, database.path)
        val warm = measure(bounds, database.path)

        val summary =
            "device: orders=${cold.scanned} items_per_order=$itemsPerOrder " +
                "file_mb=${"%.1f".format(Locale.US, database.length() / 1_048_576.0)} " +
                "rss_before_mb=${"%.1f".format(Locale.US, cold.rssBeforeMb)}"
        report(summary)
        cold.print("cold")
        warm.print("warm")
        report(
            "device-cpu: cold=${"%.0f".format(Locale.US, cold.cpuPerOrderNs)} ns/order, " +
                "warm=${"%.0f".format(Locale.US, warm.cpuPerOrderNs)} ns/order",
        )

        assertEquals("reader scanned every order", orders.toLong(), cold.scanned)
        assertEquals("reader scanned every order on the warm run", orders.toLong(), warm.scanned)
        assertEquals("rows count matches the fixture", orders, cold.orderCount)

        // VmHWM is the process high-water mark; if the report were accumulating
        // orders, this is where it would show.
        val peak = maxOf(cold.rssAfterMb, warm.rssAfterMb, cold.hwmMb, warm.hwmMb)
        assertTrue(
            "process peak ${"%.1f".format(Locale.US, peak)} MB crossed the $capMb MB cap",
            peak < capMb,
        )
        assertTrue(
            "heap grew ${"%.1f".format(Locale.US, warm.rssDeltaMb)} MB on the warm run",
            warm.rssDeltaMb < capMb,
        )

        listOf("", "-wal", "-shm").forEach { suffix ->
            File(database.path + suffix).delete()
        }
    }

    private data class Snapshot(
        val rssBeforeMb: Double,
        val rssAfterMb: Double,
        val hwmMb: Double,
        val rssDeltaMb: Double,
        val elapsedMs: Long,
        val cpuMs: Double,
        val cpuPerOrderNs: Double,
        val scanned: Long,
        val orderCount: Int,
        val revenue: Long,
    ) {
        fun print(label: String) {
            report(
                "$label: rss_before_mb=${"%.1f".format(Locale.US, rssBeforeMb)} " +
                    "rss_after_mb=${"%.1f".format(Locale.US, rssAfterMb)} " +
                    "hwm_mb=${"%.1f".format(Locale.US, hwmMb)} " +
                    "delta_mb=${"%.1f".format(Locale.US, rssDeltaMb)} wall_ms=$elapsedMs " +
                    "cpu_ms=${"%.0f".format(Locale.US, cpuMs)} " +
                    "scanned=$scanned orders=$orderCount revenue=$revenue",
            )
        }
    }

    private fun measure(bounds: PeriodBounds, path: String): Snapshot {
        val memoryBefore = readMemory()
        val cpuBefore = readCpuMillis()
        val started = System.currentTimeMillis()

        val result = summarizeFromDbBoundsCancellable(
            dbPath = path,
            bounds = bounds,
            hiddenProductIds = emptyList(),
            cancel = ReportCancelToken(),
        )
        val elapsed = System.currentTimeMillis() - started
        val cpu = readCpuMillis() - cpuBefore
        val memoryAfter = readMemory()
        return Snapshot(
            rssBeforeMb = memoryBefore.rssKb / 1024.0,
            rssAfterMb = memoryAfter.rssKb / 1024.0,
            hwmMb = memoryAfter.hwmKb / 1024.0,
            rssDeltaMb = (memoryAfter.rssKb - memoryBefore.rssKb) / 1024.0,
            elapsedMs = elapsed,
            cpuMs = cpu,
            cpuPerOrderNs = if (orders == 0) 0.0 else cpu * 1_000_000.0 / orders,
            scanned = result.scannedOrders.toLong(),
            orderCount = result.transactions.orderCount.toInt(),
            revenue = result.transactions.revenue,
        )
    }

    private data class Memory(val rssKb: Long, val hwmKb: Long)

    /** VmRSS and VmHWM of this process, in KiB. */
    private fun readMemory(): Memory {
        var rss = 0L
        var hwm = 0L
        File("/proc/self/status").forEachLine { line ->
            when {
                line.startsWith("VmRSS:") -> rss = line.kb()
                line.startsWith("VmHWM:") -> hwm = line.kb()
            }
        }
        return Memory(rssKb = rss, hwmKb = hwm)
    }

    private fun String.kb(): Long =
        trim().removePrefix("VmRSS:").removePrefix("VmHWM:").trim()
            .substringBefore(' ').toLongOrNull() ?: 0L

    /** utime + stime of this process, in milliseconds. */
    private fun readCpuMillis(): Double {
        val stat = File("/proc/self/stat").readText()
        // Field 2 is the command in parentheses and may contain spaces.
        val fields = stat.substringAfterLast(')').trim().split(' ')
        // utime is field 14, stime is 15; `fields` starts at field 3.
        val ticks = (fields.getOrNull(11)?.toLongOrNull() ?: 0L) +
            (fields.getOrNull(12)?.toLongOrNull() ?: 0L)
        // USER_HZ is 100 on Android.
        return ticks * 10.0
    }

    /**
     * Room's shipped schema, filled in one transaction.
     *
     * Only the columns the reader selects exist for real; the rest are here so
     * the file matches what Room writes and a `SELECT *` regression would still
     * see a realistic row.
     */
    private fun buildFixture(file: File) {
        val database = SQLiteDatabase.openOrCreateDatabase(file, null)
        database.execSQL(
            """
            CREATE TABLE orders (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                customer_name TEXT NOT NULL, customer_phone TEXT NOT NULL,
                date_text TEXT NOT NULL, mode TEXT NOT NULL,
                payment_method TEXT NOT NULL, instructions TEXT NOT NULL,
                discount_percent TEXT NOT NULL, shipping_idr TEXT NOT NULL,
                tax_percent TEXT NOT NULL, custom_charge_amount TEXT NOT NULL,
                custom_charge_desc TEXT NOT NULL, grand_total INTEGER NOT NULL,
                created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        database.execSQL("CREATE INDEX index_orders_created_at_id ON orders (created_at, id)")
        database.execSQL(
            """
            CREATE TABLE order_items (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                order_id INTEGER NOT NULL, product_id TEXT NOT NULL,
                name TEXT NOT NULL, subtitle TEXT, price INTEGER NOT NULL,
                qty INTEGER NOT NULL, badge_label TEXT NOT NULL,
                position INTEGER NOT NULL,
                FOREIGN KEY(order_id) REFERENCES orders(id)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        database.execSQL("CREATE INDEX index_order_items_order_id ON order_items (order_id)")
        database.version = 17

        val span = 365 * dayMs
        val start = clock - span
        database.beginTransaction()
        try {
            val orderStatement = database.compileStatement(
                """
                INSERT INTO orders (customer_name, customer_phone, date_text, mode,
                    payment_method, instructions, discount_percent, shipping_idr,
                    tax_percent, custom_charge_amount, custom_charge_desc,
                    grand_total, created_at, updated_at)
                VALUES ('Pelanggan', '0812', '21 Des 2026', 'CatalogOrder',
                    'Tunai', '', '', '', '', '', '', ?, ?, ?)
                """.trimIndent(),
            )
            val itemStatement = database.compileStatement(
                """
                INSERT INTO order_items (order_id, product_id, name, subtitle,
                    price, qty, badge_label, position)
                VALUES (?, ?, ?, NULL, ?, ?, 'PB', ?)
                """.trimIndent(),
            )
            for (id in 1..orders.toLong()) {
                // Last row must stay strictly below the half-open `end`, since
                // the reader is called with `[start, clock)`.
                val createdAt = start + id * span / (orders + 1L)
                orderStatement.clearBindings()
                orderStatement.bindLong(1, 10_000 + (id % 7) * 1_000)
                orderStatement.bindLong(2, createdAt)
                orderStatement.bindLong(3, createdAt)
                orderStatement.executeInsert()
                for (position in 0 until itemsPerOrder) {
                    val product = ((id + position) % products) + 1
                    itemStatement.clearBindings()
                    itemStatement.bindLong(1, id)
                    itemStatement.bindString(2, product.toString())
                    itemStatement.bindString(3, "Produk $product")
                    itemStatement.bindLong(4, 5_000 + product * 100)
                    itemStatement.bindLong(5, 1L + position % 3)
                    itemStatement.bindLong(6, position.toLong())
                    itemStatement.executeInsert()
                }
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        // WAL is Room's mode; a clean close folds it back into the main file so
        // the read-only Rust connection never has to open a WAL.
        database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        database.close()
    }

}

/** Both `println` (host log) and `logcat` (gradle swallows stdout). */
private fun report(message: String) {
    println(message)
    Log.i("ReportScaleDevice", message)
}
