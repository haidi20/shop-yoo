package id.warung.monitor.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportCancelled
import id.warung.monitor.feature.order.domain.REPORT_LOAD_FAILED_MESSAGE
import id.warung.monitor.feature.order.domain.REPORT_RESTART_MESSAGE
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferCancelled
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The FFI wrappers map binding exceptions to friendly failures (E1-E3).
 *
 * Fakes stand in for the generated binding: no `.so`, network, Room or
 * database is touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RustEngineErrorMappingTest {

    private val period = ReportPeriod(
        preset = ReportPreset.Today,
        zoneId = "Asia/Makassar",
        nowMillis = 1_797_681_600_000,
    )

    private class ThrowingReportEngine(private val error: Throwable) : ReportEngine {
        override fun periodBounds(period: ReportPeriod): PeriodBounds = throw error

        override fun summarizeFromDbBounds(
            dbPath: String,
            bounds: PeriodBounds,
            hiddenProductIds: Set<String>,
        ): ReportResult = throw error
    }

    private class ThrowingTransferEngine(private val error: Throwable) : TransferEngine {
        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw error

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw error

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw error

        override fun openImport(path: String): ImportSession = throw error

        override fun openImportBytes(bytes: ByteArray): ImportSession = throw error
    }

    private class CancellableTransferEngine : TransferEngine {
        var handleCreated = false
        var cancelled = false
        var exportedWith: TransferCancelHandle? = null

        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw AssertionError("not used")

        override fun newCancelHandle(): TransferCancelHandle {
            handleCreated = true
            return object : TransferCancelHandle {
                override fun cancel() {
                    cancelled = true
                }
            }
        }

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            exportedWith = cancel
            return TransferExportResult(bytes = 10, lines = 1, orders = 1, sha256 = "")
        }

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun openImport(path: String): ImportSession = throw AssertionError("not used")

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    private class CancellableReportEngine : ReportEngine {
        var cancelHandleCreated = false
        var cancelled = false
        var cancellableCalls = 0

        override fun periodBounds(period: ReportPeriod): PeriodBounds =
            PeriodBounds(startMillis = 0, endMillis = 1, zoneId = period.zoneId)

        override fun summarizeFromDbBounds(
            dbPath: String,
            bounds: PeriodBounds,
            hiddenProductIds: Set<String>,
        ): ReportResult = throw AssertionError("non-cancellable db path must not be used")

        override fun newCancelHandle(): ReportCancelHandle {
            cancelHandleCreated = true
            return object : ReportCancelHandle {
                override fun cancel() {
                    cancelled = true
                }
            }
        }

        override fun summarizeFromDbBoundsCancellable(
            dbPath: String,
            bounds: PeriodBounds,
            hiddenProductIds: Set<String>,
            cancel: ReportCancelHandle,
        ): ReportResult {
            cancellableCalls += 1
            return ReportResult(
                transactions = TransactionReport(orderCount = 1, revenue = 10, average = 10, daily = emptyList(), rows = emptyList()),
                products = ProductReport(totalQty = 1, revenue = 10, uniqueProducts = 1, rows = emptyList()),
                scannedOrders = 1,
            )
        }
    }

    @Test
    fun a_contract_mismatch_becomes_a_friendly_report_failure() {
        val engine = ErrorMappingReportEngine(
            ThrowingReportEngine(RuntimeException("UniFFI contract version mismatch: rebuild")),
        )

        val failure = assertThrows(ReportFailure::class.java) {
            engine.summarizeFromDbBounds(
                "/data/monitor.db",
                PeriodBounds(startMillis = 0, endMillis = 1, zoneId = period.zoneId),
                emptySet(),
            )
        }

        assertEquals(REPORT_RESTART_MESSAGE, failure.message)
        assertFalse(failure.message.orEmpty().contains("uniffi", ignoreCase = true))
    }

    @Test
    fun an_invalid_handle_becomes_a_friendly_export_failure() {
        val engine = ErrorMappingTransferEngine(
            ThrowingTransferEngine(Exception("UniffiHandleMap: Invalid handle")),
        )

        val failure = assertThrows(TransferFailure::class.java) {
            engine.export(
                request = TransferExportRequest(
                    dbPath = "/data/monitor.db",
                    period = period,
                ),
                outFd = 1,
                cancel = object : TransferCancelHandle {
                    override fun cancel() = Unit
                },
            )
        }

        assertEquals(REPORT_LOAD_FAILED_MESSAGE, failure.message)
    }

    @Test
    fun a_missing_library_becomes_a_friendly_import_failure() {
        val engine = ErrorMappingTransferEngine(
            ThrowingTransferEngine(UnsatisfiedLinkError("libcore_ffi.so")),
        )

        val failure = assertThrows(TransferFailure::class.java) {
            engine.openImport("/cache/import.jsonl")
        }

        assertEquals(REPORT_LOAD_FAILED_MESSAGE, failure.message)
        assertFalse(failure.message.orEmpty().contains("core_ffi"))
    }

    @Test
    fun the_decorator_forwards_a_real_cancel_handle() {
        val delegate = CancellableReportEngine()
        val engine = ErrorMappingReportEngine(delegate)

        engine.newCancelHandle().cancel()

        assertTrue(delegate.cancelHandleCreated)
        assertTrue(delegate.cancelled)
    }

    @Test
    fun the_decorator_forwards_the_cancellable_database_read() {
        val delegate = CancellableReportEngine()
        val engine = ErrorMappingReportEngine(delegate)
        val bounds = PeriodBounds(startMillis = 0, endMillis = 1, zoneId = "Asia/Makassar")

        val result = engine.summarizeFromDbBoundsCancellable(
            dbPath = "/data/monitor.db",
            bounds = bounds,
            hiddenProductIds = emptySet(),
            cancel = engine.newCancelHandle(),
        )

        assertEquals(1, delegate.cancellableCalls)
        assertEquals(1L, result.scannedOrders)
    }

    @Test
    fun report_cancelled_passes_through_the_decorator_unchanged() {
        val engine = ErrorMappingReportEngine(ThrowingReportEngine(ReportCancelled()))

        assertThrows(ReportCancelled::class.java) {
            engine.periodBounds(period)
        }
    }

    @Test
    fun the_transfer_decorator_forwards_its_cancel_handle_and_export() {
        val delegate = CancellableTransferEngine()
        val engine = ErrorMappingTransferEngine(delegate)

        val handle = engine.newCancelHandle()
        handle.cancel()
        val result = engine.export(
            request = TransferExportRequest(
                dbPath = "/data/monitor.db",
                period = period,
            ),
            outFd = 7,
            cancel = handle,
        )

        assertTrue(delegate.handleCreated)
        assertTrue(delegate.cancelled)
        assertEquals(handle, delegate.exportedWith)
        assertEquals(1, result.orders)
    }

    @Test
    fun transfer_cancelled_passes_through_the_decorator_unchanged() {
        val engine = ErrorMappingTransferEngine(ThrowingTransferEngine(TransferCancelled()))

        assertThrows(TransferCancelled::class.java) {
            engine.export(
                request = TransferExportRequest(
                    dbPath = "/data/monitor.db",
                    period = period,
                ),
                outFd = 7,
                cancel = object : TransferCancelHandle {
                    override fun cancel() = Unit
                },
            )
        }
    }
}
