package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferSendSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * The iOS sender's real export path.
 *
 * This is one of the few tests that proves the Kotlin/Native half of the C
 * ABI: `IosLanExportWriter` builds `ShopYooExportRequest`, cinterop passes it
 * to `report-ffi`, and Rust writes JSONL next to a real Room database on the
 * simulator. No stubs are involved except the clock.
 */
class IosLanExportWriterTest {

    private val noCancel = object : TransferCancelHandle {
        override fun cancel() = Unit
    }

    @Test
    fun a_snapshot_writes_a_file_the_receiver_can_preview() = runBlocking<Unit> {
        val root = Path(NSTemporaryDirectory() + "ios-lan-export-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val dbPath = testDatabasePath()
        val database = MonitorDatabase.open(dbPath)
        try {
            val orderId = database.orders().insertOrder(
                OrderEntity(
                    uid = "order-ios-1",
                    customerName = "Ani",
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

            val cache = LanExportCache(root, IosLanExportWriter())
            val file = cache.prepare(
                TransferSendSource.FullBackup(
                    TransferChangeExportRequest(
                        dbPath = dbPath,
                        deviceId = "ios-test",
                        sinceMillis = 0,
                        appVersion = "0.2.71",
                        nowMillis = NOW,
                    ),
                ),
                noCancel,
            )
            val result = file.result

            assertTrue(result.bytes > 0, "bytes must come back from Rust")
            assertEquals("lan-export-1.jsonl", file.name)
            assertEquals(result.bytes, SystemFileSystem.metadataOrNull(file.path)?.size)
            assertEquals(1, result.orders)
            assertEquals(64, result.sha256.length, "footer hash is hex")

            val text = SystemFileSystem.source(file.path).buffered().use { it.readString() }
            assertTrue(text.startsWith("{\"type\":\"meta\""), text.take(80))
            assertTrue(text.contains("\"device_id\":\"ios-test\""))
            assertTrue(text.contains("\"uid\":\"order-ios-1\""))
            assertTrue(text.trimEnd().lines().last().startsWith("{\"type\":\"footer\""))
        } finally {
            database.close()
            deleteRecursively(root)
            removeDatabase(dbPath)
        }
    }

    @Test
    fun a_period_export_over_the_cap_reports_an_indonesian_failure() = runBlocking<Unit> {
        val root = Path(NSTemporaryDirectory() + "ios-lan-export-cap-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val dbPath = testDatabasePath()
        val database = MonitorDatabase.open(dbPath)
        try {
            val failure = assertFailsWith<id.warung.monitor.feature.order.domain.TransferFailure> {
                LanExportCache(root, IosLanExportWriter()).prepare(
                    TransferSendSource.Period(
                        TransferExportRequest(
                            dbPath = dbPath,
                            period = ReportPeriod(
                                preset = ReportPreset.Range,
                                startEpochDay = 0,
                                endEpochDay = 20_000,
                                zoneId = "Asia/Makassar",
                                nowMillis = NOW,
                            ),
                            appVersion = "0.2.71",
                            nowMillis = NOW,
                            deviceId = "ios-test",
                        ),
                    ),
                    noCancel,
                )
            }
            assertEquals(
                "Rentang terlalu panjang, perkecil rentangnya",
                failure.message,
            )
            assertTrue(
                SystemFileSystem.list(root).isEmpty(),
                "the cache deletes the truncated part file after a failed export",
            )
        } finally {
            database.close()
            deleteRecursively(root)
            removeDatabase(dbPath)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-lan-export-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }

    private fun deleteRecursively(path: Path) {
        SystemFileSystem.list(path).forEach { child ->
            if (SystemFileSystem.metadataOrNull(child)?.isDirectory == true) {
                deleteRecursively(child)
            } else {
                SystemFileSystem.delete(child)
            }
        }
        SystemFileSystem.delete(path)
    }

    private companion object {
        const val NOW = 1_797_600_000_000L
    }
}
