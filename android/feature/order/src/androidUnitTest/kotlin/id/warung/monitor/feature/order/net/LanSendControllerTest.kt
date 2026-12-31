package id.warung.monitor.feature.order.net

import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.data.FdLanExportWriter
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.LanWire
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
import id.warung.monitor.feature.order.domain.TransferFormat
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import java.io.File
import kotlinx.io.files.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round trip of the real sender against the real receiver on loopback.
 *
 * Both halves run together: pair with the code the receiver shows, stream a
 * JSONL export from the cache, and surface the receiver's preview. Only the
 * Rust engine is stubbed, because the checksum and the conflict rules are
 * covered by `report-engine` tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LanSendControllerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var database: MonitorDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** Writes [payload] into the file the export cache opened. */
    private class StubEngine(private val payload: ByteArray) : TransferEngine {
        var openedFile: File? = null
        var usedChanges: TransferChangeExportRequest? = null
        var usedPeriod: TransferExportRequest? = null

        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw AssertionError("not used")

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            usedPeriod = request
            openedFile?.writeBytes(payload)
            return result()
        }

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            usedChanges = request
            openedFile?.writeBytes(payload)
            return result()
        }

        private fun result() = TransferExportResult(
            bytes = payload.size.toLong(),
            lines = 1,
            orders = 1,
            sha256 = "abc",
        )

        override fun openImport(path: String): ImportSession = throw AssertionError("not used")

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    private fun repository(engine: TransferEngine) = ReportTransferRepository(
        engine = engine,
        writer = TransferWriter(database),
    )

    private fun receiver(repository: ReportTransferRepository) = LanReceiveServer(
        repository = repository,
        dbPath = "/data/monitor.db",
        pairing = LanPairingState(
            now = System::currentTimeMillis,
            newCode = { "123456" },
            newToken = { "token-0" },
        ),
        hello = { LanWire.Hello(name = "Warung B", model = "SM-A176B", appVersion = "0.2.71") },
        cacheDir = temp.root.absolutePath,
        host = "127.0.0.1",
    )

    private fun sender(engine: StubEngine, outDir: File = temp.newFolder("out")) =
        LanSendController(
            repository = repository(engine),
            cacheDir = Path(outDir.absolutePath),
            exportRequest = {
                TransferExportRequest(
                    dbPath = "/data/monitor.db",
                    period = ReportPeriod(
                        preset = ReportPreset.Today,
                        zoneId = "Asia/Makassar",
                        nowMillis = 1_797_681_600_000,
                    ),
                    appVersion = "0.2.71",
                    nowMillis = 1_797_681_600_000,
                )
            },
            deviceId = { "android-test" },
            exportWriter = FdLanExportWriter(repository(engine)) { file ->
                engine.openedFile = file
                ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_TRUNCATE,
                )
            },
        )

    private val payload = "{\"type\":\"meta\",\"format\":\"shop-yoo-data\"}\n".toByteArray()

    @Test
    fun the_sender_pairs_streams_the_export_and_reports_the_preview() = runTest {
        val engine = StubEngine(payload)
        val server = receiver(repository(PreviewEngine()))
        val port = server.start()
        val outDir = temp.newFolder("out-send")
        val sender = sender(engine, outDir)
        try {
            sender.useManualAddress("127.0.0.1:$port")
            sender.updateCode("123456")
            val peer = (sender.state.value as LanSendState.Paired).peer

            sender.send(peer, "123456", onlyCurrentPeriod = false)

            val done = sender.state.value as LanSendState.Done
            assertEquals(2, done.insert)
            assertEquals(1, done.update)
            assertEquals(payload.size.toLong(), done.bytes)
            // "Semua data" is the snapshot, not `ReportPreset.All`: the period
            // export would be rejected by the 366-day report cap.
            assertEquals(null, engine.usedPeriod)
            assertEquals(0, engine.usedChanges?.sinceMillis)
            assertEquals("android-test", engine.usedChanges?.deviceId)
            assertEquals("0.2.71", engine.usedChanges?.appVersion)
            // The streamed cache file must be gone once the upload ends.
            assertTrue(outDir.listFiles().orEmpty().isEmpty())
        } finally {
            sender.close()
            server.stop()
        }
    }

    @Test
    fun the_current_period_choice_uses_the_report_export_of_the_screen() = runTest {
        val engine = StubEngine(payload)
        val server = receiver(repository(PreviewEngine()))
        val port = server.start()
        val sender = sender(engine)
        try {
            sender.useManualAddress("127.0.0.1:$port")
            sender.updateCode("123456")
            val peer = (sender.state.value as LanSendState.Paired).peer

            sender.send(peer, "123456", onlyCurrentPeriod = true)

            assertIs<LanSendState.Done>(sender.state.value)
            assertEquals(null, engine.usedChanges)
            assertEquals(ReportPreset.Today, engine.usedPeriod?.period?.preset)
            assertEquals(TransferFormat.Jsonl, engine.usedPeriod?.format)
            assertEquals("android-test", engine.usedPeriod?.deviceId)
        } finally {
            sender.close()
            server.stop()
        }
    }

    @Test
    fun a_wrong_code_keeps_the_sender_on_the_code_screen_with_a_message() = runTest {
        val sender = sender(StubEngine(payload))
        val server = receiver(repository(PreviewEngine()))
        val port = server.start()
        try {
            val peer = LanDiscovery.Peer(name = "Warung B", host = "127.0.0.1", port = port)

            sender.send(peer, "000000", onlyCurrentPeriod = false)

            val paired = sender.state.value as LanSendState.Paired
            assertTrue(paired.error != null)
            assertTrue(!paired.connecting)
        } finally {
            sender.close()
            server.stop()
        }
    }

    @Test
    fun an_unreachable_receiver_becomes_a_retryable_failure() = runTest {
        val sender = sender(StubEngine(payload))
        try {
            // Port 1 is never bound in the test sandbox.
            val peer = LanDiscovery.Peer(name = "mati", host = "127.0.0.1", port = 1)

            sender.send(peer, "123456", onlyCurrentPeriod = false)

            val failed = sender.state.value as LanSendState.Failed
            assertTrue(failed.retryable)
            assertEquals(peer, failed.peer)
        } finally {
            sender.close()
        }
    }

    @Test
    fun an_invalid_manual_address_stays_on_the_search_screen() = runTest {
        val sender = sender(StubEngine(payload))
        try {
            sender.useManualAddress("bukan alamat")

            val idle = sender.state.value as LanSendState.Idle
            assertTrue(idle.error != null)
        } finally {
            sender.close()
        }
    }

    /** The real receiver, but with a fixed preview tally instead of Rust. */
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
}
