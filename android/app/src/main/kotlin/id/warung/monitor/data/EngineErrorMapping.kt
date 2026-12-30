package id.warung.monitor.data

import android.util.Log
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PurchaseEngine
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.REPORT_LOAD_FAILED_MESSAGE
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportCancelled
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferCancelled
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import id.warung.monitor.feature.order.domain.toUserMessage
import kotlinx.coroutines.CancellationException

/**
 * [ReportEngine] that turns every failure into a [ReportFailure] with a
 * user-safe message.
 *
 * The binding under the delegate can throw its own error type, plain
 * [Exception]s (contract/checksum mismatch, `InternalException`), and
 * [LinkageError]s (`UnsatisfiedLinkError`, `ExceptionInInitializerError`).
 * [LinkageError] is not an [Exception], so it needs its own branch; a
 * cancellation is never swallowed.
 */
class ErrorMappingReportEngine(
    private val delegate: ReportEngine,
) : ReportEngine {

    override fun periodBounds(period: ReportPeriod): PeriodBounds =
        reportGuard { delegate.periodBounds(period) }

    override fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
    ): ReportResult = reportGuard {
        delegate.summarizeFromDbBounds(dbPath, bounds, hiddenProductIds)
    }

    override fun newCancelHandle(): ReportCancelHandle = reportGuard {
        delegate.newCancelHandle()
    }

    override fun summarizeFromDbBoundsCancellable(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
        cancel: ReportCancelHandle,
    ): ReportResult = reportGuard {
        delegate.summarizeFromDbBoundsCancellable(dbPath, bounds, hiddenProductIds, cancel)
    }
}

/** [TransferEngine] with the same failure mapping as [ErrorMappingReportEngine]. */
class ErrorMappingTransferEngine(
    private val delegate: TransferEngine,
) : TransferEngine {

    override fun previewExport(request: TransferExportRequest): TransferExportPreview =
        transferGuard { delegate.previewExport(request) }

    override fun newCancelHandle(): TransferCancelHandle = transferGuard {
        delegate.newCancelHandle()
    }

    override fun export(
        request: TransferExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult = transferGuard { delegate.export(request, outFd, cancel) }

    override fun openImport(path: String): ImportSession =
        transferGuard { GuardedImportSession(delegate.openImport(path)) }

    override fun exportChanges(
        request: TransferChangeExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult = transferGuard { delegate.exportChanges(request, outFd, cancel) }

    override fun openImportBytes(bytes: ByteArray): ImportSession =
        transferGuard { GuardedImportSession(delegate.openImportBytes(bytes)) }
}

/** [PurchaseEngine] with the same failure mapping as [ErrorMappingReportEngine]. */
class ErrorMappingPurchaseEngine(
    private val delegate: PurchaseEngine,
) : PurchaseEngine {

    override fun summarizeFromDb(dbPath: String, period: ReportPeriod): PurchaseReport =
        reportGuard { delegate.summarizeFromDb(dbPath, period) }

    override fun suggestPriceFromDb(
        dbPath: String,
        productId: String,
        unit: String,
        supplierKey: String,
    ): PriceSuggestion? = reportGuard {
        delegate.suggestPriceFromDb(dbPath, productId, unit, supplierKey)
    }

    override fun suggestPricesFromDb(
        dbPath: String,
        lookups: List<PriceLookup>,
        supplierKey: String,
    ): List<PriceSuggestion?> = reportGuard {
        delegate.suggestPricesFromDb(dbPath, lookups, supplierKey)
    }
}

private class GuardedImportSession(
    private val delegate: ImportSession,
) : ImportSession {

    override fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview =
        transferGuard { delegate.preview(dbPath, policy) }

    override fun nextBatch(maxRows: Int) = transferGuard { delegate.nextBatch(maxRows) }

    override fun acknowledge(rows: Int) = transferGuard { delegate.acknowledge(rows) }

    override fun summary(): TransferSummary = transferGuard { delegate.summary() }

    override fun close() = delegate.close()
}

/** Runs one report call, mapping every failure to a safe [ReportFailure]. */
internal inline fun <T> reportGuard(block: () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (already: ReportFailure) {
    throw already
} catch (cancelled: ReportCancelled) {
    throw cancelled
} catch (error: Exception) {
    Log.d(REPORT_TAG, "report call failed", error)
    throw ReportFailure(error.toUserMessage("Laporan gagal dihitung"), error)
} catch (error: LinkageError) {
    Log.d(REPORT_TAG, "report library failed to load", error)
    throw ReportFailure(error.toUserMessage(REPORT_LOAD_FAILED_MESSAGE), error)
}

/** Runs one transfer call, mapping every failure to a safe [TransferFailure]. */
internal inline fun <T> transferGuard(block: () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (already: TransferFailure) {
    throw already
} catch (cancelled: TransferCancelled) {
    throw cancelled
} catch (error: Exception) {
    Log.d(TRANSFER_TAG, "transfer call failed", error)
    throw TransferFailure(error.toUserMessage("Proses data gagal"), error)
} catch (error: LinkageError) {
    Log.d(TRANSFER_TAG, "transfer library failed to load", error)
    throw TransferFailure(error.toUserMessage(REPORT_LOAD_FAILED_MESSAGE), error)
}

private const val REPORT_TAG = "RustReportEngine"
private const val TRANSFER_TAG = "RustTransferEngine"
