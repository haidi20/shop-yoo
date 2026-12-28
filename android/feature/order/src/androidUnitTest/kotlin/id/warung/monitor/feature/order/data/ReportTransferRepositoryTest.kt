package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReportTransferRepositoryTest {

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

    private class RecordingDispatcher : CoroutineDispatcher() {
        var dispatches = 0

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches += 1
            block.run()
        }
    }

    private class PreviewEngine : TransferEngine {
        var outFd: Long? = null
        var exportedWith: TransferCancelHandle? = null

        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            TransferExportPreview(orders = 1, items = 1, products = 1, estimatedBytes = 1)

        override fun newCancelHandle(): TransferCancelHandle = object : TransferCancelHandle {
            override fun cancel() = Unit
        }

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            this.outFd = outFd
            exportedWith = cancel
            return TransferExportResult(bytes = 10, lines = 1, orders = 1, sha256 = "")
        }

        override fun openImport(path: String): ImportSession = throw AssertionError("not used")

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    private val request = TransferExportRequest(
        dbPath = "/data/monitor.db",
        period = ReportPeriod(
            preset = ReportPreset.Today,
            zoneId = "Asia/Makassar",
            nowMillis = 1_797_681_600_000,
        ),
    )

    @Test
    fun preview_export_uses_the_configured_background_dispatcher() = runTest {
        val dispatcher = RecordingDispatcher()
        val repository = ReportTransferRepository(
            engine = PreviewEngine(),
            writer = TransferWriter(database),
            dispatcher = dispatcher,
        )

        val preview = repository.previewExport(request)

        assertEquals(1, preview?.orders)
        assertEquals(1, dispatcher.dispatches)
    }

    @Test
    fun export_forwards_the_cancel_handle_on_the_background_dispatcher() = runTest {
        val dispatcher = RecordingDispatcher()
        val engine = PreviewEngine()
        val repository = ReportTransferRepository(
            engine = engine,
            writer = TransferWriter(database),
            dispatcher = dispatcher,
        )
        val handle = repository.newCancelHandle()!!

        val result = repository.export(request, outFd = 7, cancel = handle)

        assertEquals(1, result?.orders)
        assertEquals(7L, engine.outFd)
        assertSame(handle, engine.exportedWith)
        assertEquals(1, dispatcher.dispatches)
    }
}
