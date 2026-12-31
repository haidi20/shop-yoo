package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * The iOS "Simpan berkas" half of the C ABI: preview counts and a path
 * export for a period, against a real Room file.
 *
 * Rust writes into the path the share sheet will offer, so these tests check
 * the bytes on disk, not just the returned summary.
 */
class IosTransferEngineTest {

    private val noCancel = object : TransferCancelHandle {
        override fun cancel() = Unit
    }

    @Test
    fun preview_counts_the_period_without_writing_a_file() = runBlocking<Unit> {
        val dbPath = testDatabasePath()
        val database = MonitorDatabase.open(dbPath)
        try {
            seed(database)
            val engine = IosTransferEngine()
            val request = request(dbPath, TransferFormat.Csv)
            val preview = engine.previewExport(request)

            assertEquals(1, preview.orders, preview.toString())
            assertEquals(1, preview.items, preview.toString())
            assertEquals(1, preview.products, preview.toString())
            assertEquals(0, preview.purchases, preview.toString())
            assertTrue(preview.estimatedBytes > 0, preview.toString())
        } finally {
            database.close()
            removeDatabase(dbPath)
        }
    }

    @Test
    fun export_to_path_writes_the_csv_the_sheet_offers() = runBlocking<Unit> {
        val dbPath = testDatabasePath()
        val outPath = testFilePath("csv")
        val database = MonitorDatabase.open(dbPath)
        try {
            seed(database)
            val engine = IosTransferEngine()
            val result = engine.exportToPath(
                request(dbPath, TransferFormat.Csv),
                outPath,
                noCancel,
            )
            assertTrue(result.bytes > 0, result.toString())
            assertEquals(1, result.orders, result.toString())
            assertEquals(result.bytes, SystemFileSystem.metadataOrNull(Path(outPath))?.size)

            val text = SystemFileSystem.source(Path(outPath)).buffered().use { it.readString() }
            assertTrue(text.startsWith("\uFEFFTransaksi\n"), text.take(40))
            assertTrue(
                text.contains("id;tanggal;pelanggan;metode_bayar;jumlah_item;total"),
                text.take(160),
            )
            assertTrue(text.contains("Ani"), text.take(400))
        } finally {
            database.close()
            removeDatabase(dbPath)
            removeFile(outPath)
        }
    }

    @Test
    fun export_to_path_can_still_write_jsonl_for_import() = runBlocking<Unit> {
        val dbPath = testDatabasePath()
        val outPath = testFilePath("jsonl")
        val database = MonitorDatabase.open(dbPath)
        try {
            seed(database)
            val engine = IosTransferEngine()
            val result = engine.exportToPath(
                request(dbPath, TransferFormat.Jsonl),
                outPath,
                noCancel,
            )
            assertEquals(1, result.orders, result.toString())
            val text = SystemFileSystem.source(Path(outPath)).buffered().use { it.readString() }
            assertTrue(text.startsWith("{\"type\":\"meta\""), text.take(80))
            assertTrue(text.trimEnd().lines().last().startsWith("{\"type\":\"footer\""))
        } finally {
            database.close()
            removeDatabase(dbPath)
            removeFile(outPath)
        }
    }

    private suspend fun seed(database: MonitorDatabase) {
        val orderId = database.orders().insertOrder(
            OrderEntity(
                uid = "order-ios-export-1",
                customerName = "Ani",
                customerPhone = "",
                dateText = "19/12/2026",
                mode = "Dine-in",
                paymentMethod = "Tunai",
                instructions = "",
                discountIdr = "0",
                shippingIdr = "0",
                taxPercent = "0",
                customChargeAmount = "0",
                customChargeDesc = "",
                grandTotal = 15_000,
                createdAt = NOW,
                updatedAt = NOW,
                updatedBy = "ios-test",
            ),
        )
        database.orders().insertItems(
            listOf(
                OrderItemEntity(
                    orderId = orderId,
                    productId = "p1",
                    name = "Pempek bulat",
                    subtitle = null,
                    price = 15_000,
                    qty = 1,
                    badgeLabel = "PB",
                    position = 0,
                ),
            ),
        )
    }

    private fun request(dbPath: String, format: TransferFormat) = TransferExportRequest(
        dbPath = dbPath,
        period = ReportPeriod(
            preset = ReportPreset.Today,
            zoneId = "Asia/Makassar",
            nowMillis = NOW,
        ),
        format = format,
        appVersion = "0.2.71",
        nowMillis = NOW,
        deviceId = "ios-test",
    )

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-export-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun testFilePath(extension: String): String =
        "${NSTemporaryDirectory()}shop-yoo-export-${NSUUID().UUIDString}.$extension"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun removeFile(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    private companion object {
        const val NOW = 1_797_600_000_000L
    }
}
