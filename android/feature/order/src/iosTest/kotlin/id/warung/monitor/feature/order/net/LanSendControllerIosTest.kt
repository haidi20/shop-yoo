package id.warung.monitor.feature.order.net

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.monitorDatabasePath
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.data.LanExportWriter
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSendSource
import id.warung.monitor.feature.order.domain.TransferSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.sink
import kotlinx.io.buffered
import kotlinx.io.writeString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * Sender of the LAN transfer over a real loopback socket on the iOS simulator.
 *
 * The receiver is the real [LanReceiveServer]; only the Rust engine is stubbed.
 * That proves the shared controller, the CIO client, and the path-based body
 * stream work on Kotlin/Native, which is exactly what Android cannot cover.
 */
class LanSendControllerIosTest {

    private val payload = "{\"type\":\"meta\",\"format\":\"shop-yoo-data\"}\n"

    /** Writes [payload] into the part file the cache hands over, like Rust would. */
    private class StubWriter(private val payload: String) : LanExportWriter {
        var usedSource: TransferSendSource? = null

        override suspend fun write(
            source: TransferSendSource,
            target: Path,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            usedSource = source
            SystemFileSystem.sink(target).buffered().use { it.writeString(payload) }
            return TransferExportResult(
                bytes = payload.encodeToByteArray().size.toLong(),
                lines = 1,
                orders = 1,
                sha256 = "abc",
            )
        }
    }

    private class PreviewEngine : TransferEngine {
        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw AssertionError("not used")

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun openImport(path: String): ImportSession = object : ImportSession {
            override fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview =
                TransferPreview(
                    counts = TransferCounts(insert = 2, update = 1),
                    orders = 3,
                    items = 4,
                    catalog = 1,
                    paymentMethods = 1,
                    hasStore = true,
                    errors = emptyList(),
                    errorsTruncated = false,
                    version = 3,
                    dbSchema = 19,
                    appVersion = "0.2.71",
                    exportedAt = "2026-12-30T10:00:00Z",
                )

            override fun nextBatch(maxRows: Int): TransferBatch? = null
            override fun acknowledge(rows: Int) = Unit
            override fun summary(): TransferSummary = TransferSummary()
            override fun close() = Unit
        }

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    @Test
    fun the_ios_sender_pairs_streams_and_reports_the_preview() = runBlocking<Unit> {
        val root = Path(NSTemporaryDirectory() + "lan-ios-send-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val outDir = Path(root, "out")
        val database = MonitorDatabase.open(monitorDatabasePath())
        val preview = PreviewEngine()
        val receiver = LanReceiveServer(
            repository = ReportTransferRepository(engine = preview, writer = TransferWriter(database)),
            dbPath = monitorDatabasePath(),
            pairing = LanPairingState(
                now = { 1_000_000L },
                newCode = { "123456" },
                newToken = { "token-ios" },
            ),
            hello = { id.warung.monitor.feature.order.domain.LanWire.Hello("Warung iOS", "iPhone", "0.2.71") },
            cacheDir = Path(root, "in").toString(),
            host = "127.0.0.1",
        )
        val writer = StubWriter(payload)
        val sender = LanSendController(
            repository = ReportTransferRepository(engine = PreviewEngine(), writer = TransferWriter(database)),
            cacheDir = outDir,
            exportRequest = {
                TransferExportRequest(
                    dbPath = monitorDatabasePath(),
                    period = ReportPeriod(
                        preset = ReportPreset.Today,
                        zoneId = "Asia/Makassar",
                        nowMillis = 1_797_681_600_000,
                    ),
                    appVersion = "0.2.71",
                    nowMillis = 1_797_681_600_000,
                )
            },
            deviceId = { "ios-test" },
            exportWriter = writer,
        )
        val port = receiver.start()
        try {
            assertTrue(port > 0, "bound port was $port")
            sender.useManualAddress("127.0.0.1:$port")
            val peer = assertIs<LanSendState.Paired>(sender.state.value).peer

            sender.send(peer, "123456", onlyCurrentPeriod = false)

            val done = assertIs<LanSendState.Done>(sender.state.value, "state=${sender.state.value}")
            assertEquals(2, done.insert)
            assertEquals(1, done.update)
            assertEquals(payload.encodeToByteArray().size.toLong(), done.bytes)

            // "Semua data" is the snapshot call, not a report period.
            val source = assertIs<TransferSendSource.FullBackup>(writer.usedSource)
            assertEquals(0, source.request.sinceMillis)
            assertEquals("ios-test", source.request.deviceId)

            // Nothing may be left in the sender's cache after the upload.
            assertTrue(SystemFileSystem.list(outDir).isEmpty())
            assertIs<LanReceiveState.Ready>(receiver.state.value)
        } finally {
            sender.close()
            receiver.shutdown()
            database.close()
            deleteRecursively(root)
        }
    }

    @Test
    fun a_wrong_code_keeps_the_ios_sender_on_the_code_screen() = runBlocking<Unit> {
        val root = Path(NSTemporaryDirectory() + "lan-ios-wrong-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val database = MonitorDatabase.open(monitorDatabasePath())
        val receiver = LanReceiveServer(
            repository = ReportTransferRepository(engine = PreviewEngine(), writer = TransferWriter(database)),
            dbPath = monitorDatabasePath(),
            pairing = LanPairingState(
                now = { 1_000_000L },
                newCode = { "123456" },
                newToken = { "token-ios" },
            ),
            hello = { id.warung.monitor.feature.order.domain.LanWire.Hello("Warung iOS", "iPhone", "0.2.71") },
            cacheDir = Path(root, "in").toString(),
            host = "127.0.0.1",
        )
        val sender = LanSendController(
            repository = ReportTransferRepository(engine = PreviewEngine(), writer = TransferWriter(database)),
            cacheDir = Path(root, "out"),
            exportRequest = {
                TransferExportRequest(
                    dbPath = monitorDatabasePath(),
                    period = ReportPeriod(
                        preset = ReportPreset.Today,
                        zoneId = "Asia/Makassar",
                        nowMillis = 1_797_681_600_000,
                    ),
                    appVersion = "0.2.71",
                    nowMillis = 1_797_681_600_000,
                )
            },
            deviceId = { "ios-test" },
            exportWriter = StubWriter(payload),
        )
        val port = receiver.start()
        try {
            val peer = LanDiscovery.Peer(name = "Warung iOS", host = "127.0.0.1", port = port)

            sender.send(peer, "000000", onlyCurrentPeriod = false)

            val paired = assertIs<LanSendState.Paired>(sender.state.value, "state=${sender.state.value}")
            assertTrue(paired.error != null)
            assertTrue(!paired.connecting)
        } finally {
            sender.close()
            receiver.shutdown()
            database.close()
            deleteRecursively(root)
        }
    }

    /** `SystemFileSystem.delete` is not recursive, so the nested cache dirs go first. */
    private fun deleteRecursively(path: Path) {
        if (!SystemFileSystem.exists(path)) return
        if (SystemFileSystem.metadataOrNull(path)?.isDirectory == true) {
            SystemFileSystem.list(path).forEach(::deleteRecursively)
        }
        SystemFileSystem.delete(path, mustExist = false)
    }
}
