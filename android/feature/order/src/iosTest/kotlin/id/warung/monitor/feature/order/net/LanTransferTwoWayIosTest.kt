package id.warung.monitor.feature.order.net

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.data.IosLanExportWriter
import id.warung.monitor.feature.order.data.IosTransferEngine
import id.warung.monitor.feature.order.data.ImportOutcome
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.LanWire
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferExportRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * Two devices end to end on the simulator, with no stub between them.
 *
 * The sender runs the real [IosLanExportWriter] (Rust writes the JSONL), the
 * receiver runs the real [IosTransferEngine] (C ABI import, JSON batches),
 * and the file travels over a real loopback socket. It is the closest the
 * repository can get to "Android mengirim ke iOS" without a second phone: the
 * only Android-specific piece left out is the `ParcelFileDescriptor` writer,
 * which is covered by `LanSendControllerTest`.
 *
 * Scenario: the receiver holds day 1 and an older day 2; the sender knows a
 * newer day 2 and day 3. Day 1 must survive, day 2 must be replaced, day 3
 * must be inserted, and the totals must match what the preview promised.
 */
class LanTransferTwoWayIosTest {

    @Test
    fun a_real_sender_fills_a_real_receiver_without_losing_old_rows() = runBlocking<Unit> {
        val sourcePath = testDatabasePath()
        val targetPath = testDatabasePath()
        val root = Path(NSTemporaryDirectory() + "lan-two-way-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val source = MonitorDatabase.open(sourcePath)
        val target = MonitorDatabase.open(targetPath)
        try {
            source.orders().insertOrder(order("uid-day-2", "Hari 2 (baru)", updatedAt = DAY_2 + 60_000))
            source.orders().insertOrder(order("uid-day-3", "Hari 3", updatedAt = DAY_3))

            target.orders().insertOrder(order("uid-day-1", "Hari 1", updatedAt = DAY_1))
            target.orders().insertOrder(order("uid-day-2", "Hari 2 (lama)", updatedAt = DAY_2))

            val receiverRepository = ReportTransferRepository(
                engine = IosTransferEngine(),
                writer = TransferWriter(target, localDeviceId = { "android-penerima" }),
            )
            val receiver = LanReceiveServer(
                repository = receiverRepository,
                dbPath = targetPath,
                pairing = LanPairingState(
                    now = { 1_000_000L },
                    newCode = { "246810" },
                    newToken = { "token-two-way" },
                ),
                hello = { LanWire.Hello("Warung penerima", "iPhone", "0.2.71") },
                cacheDir = Path(root, "in").toString(),
                host = "127.0.0.1",
            )
            val sender = LanSendController(
                repository = ReportTransferRepository(
                    engine = IosTransferEngine(),
                    writer = TransferWriter(source),
                ),
                cacheDir = Path(root, "out"),
                exportRequest = {
                    TransferExportRequest(
                        dbPath = sourcePath,
                        period = ReportPeriod(
                            preset = ReportPreset.Today,
                            zoneId = "Asia/Makassar",
                            nowMillis = NOW,
                        ),
                        appVersion = "0.2.71",
                        nowMillis = NOW,
                    )
                },
                deviceId = { "ios-pengirim" },
                exportWriter = IosLanExportWriter(),
            )
            val port = receiver.start()
            try {
                assertTrue(port > 0, "bound port was $port")
                sender.useManualAddress("127.0.0.1:$port")
                val peer = assertIs<LanSendState.Paired>(sender.state.value).peer

                sender.send(peer, "246810", onlyCurrentPeriod = false)

                assertIs<LanSendState.Done>(sender.state.value, "state=${sender.state.value}")
                val ready = assertIs<LanReceiveState.Ready>(receiver.state.value)
                // One replacement (day 2), one insertion (day 3), nothing else.
                assertEquals(1, ready.preview.counts.insert, ready.preview.toString())
                assertEquals(1, ready.preview.counts.update, ready.preview.toString())
                assertEquals(0, ready.preview.counts.error, ready.preview.toString())
                assertTrue(SystemFileSystem.list(Path(root, "out")).isEmpty())

                val pending = assertNotNull(receiver.pendingUpload())
                val outcome = receiverRepository.import(pending.session)
                assertIs<ImportOutcome.Finished>(outcome)
                receiver.release(pending)
                receiver.markDone(
                    insert = outcome.summary.insert,
                    update = outcome.summary.update,
                    skip = outcome.summary.skip,
                    error = outcome.summary.error,
                )
                assertIs<LanReceiveState.Done>(receiver.state.value)

                val orders = target.orders().all().map { it.order }.associateBy { it.uid }
                assertEquals(3, orders.size, "day 1 must survive the transfer")
                assertEquals("Hari 1", orders["uid-day-1"]?.customerName)
                assertEquals("Hari 2 (baru)", orders["uid-day-2"]?.customerName)
                assertEquals(DAY_2 + 60_000, orders["uid-day-2"]?.updatedAt)
                assertEquals("Hari 3", orders["uid-day-3"]?.customerName)
                assertEquals(DAY_3, orders["uid-day-3"]?.updatedAt)
                assertEquals("ios-pengirim", orders["uid-day-3"]?.updatedBy)
            } finally {
                sender.close()
                receiver.shutdown()
            }
        } finally {
            source.close()
            target.close()
            deleteRecursively(root)
            removeDatabase(sourcePath)
            removeDatabase(targetPath)
        }
    }

    private fun order(uid: String, name: String, updatedAt: Long) = OrderEntity(
        uid = uid,
        customerName = name,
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
        grandTotal = 10_000,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        updatedBy = "ios-pengirim",
    )

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-two-way-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!SystemFileSystem.exists(path)) return
        SystemFileSystem.list(path).forEach { child ->
            if (SystemFileSystem.metadataOrNull(child)?.isDirectory == true) {
                deleteRecursively(child)
            } else {
                SystemFileSystem.delete(child)
            }
        }
        if (SystemFileSystem.metadataOrNull(path)?.isDirectory == true) {
            SystemFileSystem.delete(path)
        }
    }

    private companion object {
        const val NOW = 1_797_600_000_000L
        const val DAY_1 = 1_797_512_400_000L
        const val DAY_2 = DAY_1 + 86_400_000L
        const val DAY_3 = DAY_2 + 86_400_000L
    }
}
