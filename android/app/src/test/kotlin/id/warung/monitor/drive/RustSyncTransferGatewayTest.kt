package id.warung.monitor.drive

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferLineError
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RustSyncTransferGatewayTest {

    private lateinit var context: Context
    private lateinit var database: MonitorDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeSession(
        private val previewResult: TransferPreview,
        batches: List<TransferBatch>,
        private val onPreview: (String, TransferConflictPolicy) -> Unit,
        private val onNextBatch: () -> Unit,
        private val onAcknowledge: (Int) -> Unit,
        private val onClose: () -> Unit,
    ) : ImportSession {
        private val remaining = ArrayDeque(batches)

        override fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview {
            onPreview(dbPath, policy)
            return previewResult
        }

        override fun nextBatch(maxRows: Int): TransferBatch? {
            onNextBatch()
            return remaining.removeFirstOrNull()
        }

        override fun acknowledge(rows: Int) {
            onAcknowledge(rows)
        }

        override fun summary(): TransferSummary = TransferSummary()

        override fun close() {
            onClose()
        }
    }

    private class FakeTransferEngine(
        private val exportedBytes: ByteArray,
        private val preview: TransferPreview,
        private val batches: List<TransferBatch> = emptyList(),
        private val cacheDir: File,
    ) : TransferEngine {
        var exportedRequest: TransferChangeExportRequest? = null
        var exportedFd: Long? = null
        var openedBytes: ByteArray? = null
        var previewDbPath: String? = null
        var previewPolicy: TransferConflictPolicy? = null
        var nextBatchCalls = 0
        val acknowledged = mutableListOf<Int>()
        var closed = false

        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw AssertionError("not used")

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun openImport(path: String): ImportSession = throw AssertionError("not used")

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            exportedRequest = request
            exportedFd = outFd
            val tempFile = cacheDir.listFiles().orEmpty()
                .filter { it.name.startsWith("sync-export-") && it.name.endsWith(".jsonl") }
                .maxByOrNull { it.lastModified() }
                ?: error("gateway did not create a temp export file")
            tempFile.writeBytes(exportedBytes)
            return TransferExportResult(
                bytes = exportedBytes.size.toLong(),
                lines = 2,
                orders = 1,
                sha256 = "abc",
            )
        }

        override fun openImportBytes(bytes: ByteArray): ImportSession {
            openedBytes = bytes
            return FakeSession(
                previewResult = preview,
                batches = batches,
                onPreview = { dbPath, policy ->
                    previewDbPath = dbPath
                    previewPolicy = policy
                },
                onNextBatch = { nextBatchCalls += 1 },
                onAcknowledge = { acknowledged += it },
                onClose = { closed = true },
            )
        }
    }

    private fun preview(
        errors: List<TransferLineError> = emptyList(),
        counts: TransferCounts = TransferCounts(insert = 1, update = 2),
    ): TransferPreview = TransferPreview(
        counts = counts,
        orders = 1,
        items = 0,
        catalog = 0,
        paymentMethods = 0,
        hasStore = false,
        errors = errors,
        errorsTruncated = false,
        version = 3,
        dbSchema = 19,
        appVersion = "0.2.15",
        exportedAt = "2026-12-28T07:00:00Z",
    )

    private fun batch(): TransferBatch = TransferBatch(
        entries = emptyList(),
        skipped = 0,
        lastLine = 1,
        finished = true,
    )

    @Test
    fun exportChangesStreamsToCacheAndDeletesTheTemporaryFile() = runTest {
        val bytes = "{\"type\":\"meta\"}\n{\"type\":\"footer\"}\n".toByteArray()
        val engine = FakeTransferEngine(
            exportedBytes = bytes,
            preview = preview(),
            cacheDir = context.cacheDir,
        )
        val gateway = RustSyncTransferGateway(
            engine = engine,
            writer = TransferWriter(database),
            context = context,
            dbPath = "/tmp/unused.db",
        )
        val request = TransferChangeExportRequest(
            dbPath = "/tmp/unused.db",
            deviceId = "android-current",
            sinceMillis = 123,
        )

        val exported = gateway.exportChanges(request)

        assertArrayEquals(bytes, exported.bytes)
        assertEquals(2, exported.result.lines)
        assertNotNull(engine.exportedFd)
        assertEquals(request, engine.exportedRequest)
        assertTrue(
            "temporary export must be removed",
            context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("sync-export-") },
        )
    }

    @Test
    fun applyChangesPreviewsWritesAndAcknowledgesEveryBatch() = runTest {
        val preview = preview()
        val engine = FakeTransferEngine(
            exportedBytes = ByteArray(0),
            preview = preview,
            batches = listOf(batch(), batch()),
            cacheDir = context.cacheDir,
        )
        val gateway = RustSyncTransferGateway(
            engine = engine,
            writer = TransferWriter(database),
            context = context,
            dbPath = "/data/monitor.db",
        )
        val bytes = "{\"type\":\"meta\"}\n".toByteArray()

        val applied = gateway.applyChanges(bytes)

        assertEquals(preview, applied)
        assertArrayEquals(bytes, engine.openedBytes)
        assertEquals("/data/monitor.db", engine.previewDbPath)
        assertEquals(TransferConflictPolicy.UpdateIfNewer, engine.previewPolicy)
        assertEquals(3, engine.nextBatchCalls) // two batches plus the terminating null
        assertEquals(listOf(0, 0), engine.acknowledged)
        assertTrue(engine.closed)
    }

    @Test
    fun applyChangesDoesNotWriteWhenPreviewReportsErrors() = runTest {
        val preview = preview(
            errors = listOf(TransferLineError(line = 3, reason = "rusak")),
            counts = TransferCounts(error = 1),
        )
        val engine = FakeTransferEngine(
            exportedBytes = ByteArray(0),
            preview = preview,
            batches = listOf(batch()),
            cacheDir = context.cacheDir,
        )
        val gateway = RustSyncTransferGateway(
            engine = engine,
            writer = TransferWriter(database),
            context = context,
            dbPath = "/data/monitor.db",
        )

        val applied = gateway.applyChanges("{}".toByteArray())

        assertEquals(preview, applied)
        assertEquals(0, engine.nextBatchCalls)
        assertTrue(engine.acknowledged.isEmpty())
        assertTrue(engine.closed)
    }
}
