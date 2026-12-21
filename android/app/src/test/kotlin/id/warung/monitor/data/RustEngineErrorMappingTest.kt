package id.warung.monitor.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.REPORT_LOAD_FAILED_MESSAGE
import id.warung.monitor.feature.order.domain.REPORT_RESTART_MESSAGE
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.ReportOrderInput
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

        override fun summarizeTransactions(
            period: ReportPeriod,
            orders: List<ReportOrderInput>,
        ): TransactionReport = throw error

        override fun summarizeProducts(
            period: ReportPeriod,
            orders: List<ReportOrderInput>,
        ): ProductReport = throw error

        override fun summarizeFromDb(
            dbPath: String,
            period: ReportPeriod,
            hiddenProductIds: Set<String>,
        ): ReportResult = throw error

        override fun summarizeFromDbBounds(
            dbPath: String,
            bounds: PeriodBounds,
            hiddenProductIds: Set<String>,
        ): ReportResult = throw error
    }

    private class ThrowingTransferEngine(private val error: Throwable) : TransferEngine {
        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw error

        override fun export(request: TransferExportRequest, outFd: Long): TransferExportResult =
            throw error

        override fun openImport(path: String): ImportSession = throw error
    }

    @Test
    fun a_contract_mismatch_becomes_a_friendly_report_failure() {
        val engine = ErrorMappingReportEngine(
            ThrowingReportEngine(RuntimeException("UniFFI contract version mismatch: rebuild")),
        )

        val failure = assertThrows(ReportFailure::class.java) {
            engine.summarizeFromDb("/data/monitor.db", period, emptySet())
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
}
