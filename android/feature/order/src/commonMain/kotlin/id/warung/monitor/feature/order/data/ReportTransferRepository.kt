package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * The two import calls the receiver needs, without the export surface.
 *
 * The LAN receiver only opens a file and previews it; depending on the whole
 * [ReportTransferRepository] would drag Room's writer into every test and into
 * the iOS transport. [ReportTransferRepository] implements this.
 */
interface TransferImportSource {

    /** Opens a file already in the platform cache; null without an engine. */
    suspend fun openImport(path: String): ImportSession?

    /** Validates the file against the database; nothing is written. */
    suspend fun preview(
        session: ImportSession,
        dbPath: String,
        policy: TransferConflictPolicy,
    ): TransferPreview
}

/** How an import ended. */
sealed interface ImportOutcome {
    /** Every batch was written and acknowledged. */
    data class Finished(val summary: TransferSummary) : ImportOutcome

    /** The cashier cancelled; the acknowledged prefix stays saved. */
    data class Cancelled(val summary: TransferSummary) : ImportOutcome
}

/** Progress of one running import. */
data class ImportProgress(
    val written: Int,
    val lastLine: Int,
    val summary: TransferSummary,
)

/**
 * Runs an import against the database.
 *
 * Rust parses, validates, previews, and prepares each batch; this class only
 * writes a batch through [TransferWriter], acknowledges it in Rust, and
 * repeats. A crash or cancel between batches leaves a consistent prefix
 * because every batch is its own transaction and the upsert is idempotent.
 */
class ReportTransferRepository(
    private val engine: TransferEngine?,
    private val writer: TransferWriter,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : TransferImportSource {

    suspend fun previewExport(request: TransferExportRequest): TransferExportPreview? =
        withContext(dispatcher) { engine?.previewExport(request) }

    fun newCancelHandle(): TransferCancelHandle? = engine?.newCancelHandle()

    suspend fun export(
        request: TransferExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult? = withContext(dispatcher) {
        engine?.export(request, outFd, cancel)
    }

    /**
     * Writes the export to a local path instead of a descriptor.
     *
     * Used by platforms without SAF; a null engine keeps returning null so the
     * caller shows "mesin laporan tidak tersedia" instead of a stack trace.
     */
    suspend fun exportToPath(
        request: TransferExportRequest,
        path: String,
        cancel: TransferCancelHandle,
    ): TransferExportResult? = withContext(dispatcher) {
        engine?.exportToPath(request, path, cancel)
    }

    /**
     * Writes a change file or whole-database snapshot to [outFd].
     *
     * `sinceMillis = 0` is the full backup: unlike [export], it is not bound
     * to a report period, so it is not capped by the 366-day report range.
     */
    suspend fun exportChanges(
        request: TransferChangeExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult? = withContext(dispatcher) {
        engine?.exportChanges(request, outFd, cancel)
    }

    /**
     * Copies the SAF file to the cache and opens it in Rust.
     *
     * The copy is a plain stream copy; Rust never sees a content URI and no
     * parsing happens in Kotlin. The cache file is deleted by the caller
     * after [closeImport].
     */
    override suspend fun openImport(path: String): ImportSession? =
        withContext(dispatcher) { engine?.openImport(path) }

    override suspend fun preview(
        session: ImportSession,
        dbPath: String,
        policy: TransferConflictPolicy,
    ): TransferPreview = withContext(dispatcher) { session.preview(dbPath, policy) }

    /**
     * Writes every remaining batch, reporting progress per batch.
     *
     * Cancellation is cooperative: it is checked before each batch, so the
     * batch being written always finishes or rolls back as a whole. With
     * [singleTransaction] (the "Ganti semua" policy) every batch shares one
     * transaction, so a cancel rolls back all of it and surfaces as
     * `CancellationException`; the caller treats that as "tidak ada perubahan".
     */
    suspend fun import(
        session: ImportSession,
        maxRows: Int = BATCH_ROWS,
        singleTransaction: Boolean = false,
        onProgress: (ImportProgress) -> Unit = {},
    ): ImportOutcome = withContext(dispatcher) {
        if (singleTransaction) {
            writer.inTransaction {
                runBatches(session, maxRows, onProgress) {
                    // Throwing keeps Room from committing the partial import.
                    throw CancellationException("import dibatalkan")
                }
            }
        } else {
            runBatches(session, maxRows, onProgress) {
                ImportOutcome.Cancelled(session.summary())
            }
        }
    }

    private suspend fun runBatches(
        session: ImportSession,
        maxRows: Int,
        onProgress: (ImportProgress) -> Unit,
        onCancel: () -> ImportOutcome,
    ): ImportOutcome {
        var written = 0
        while (true) {
            if (!currentCoroutineContext().isActive) {
                return onCancel()
            }
            val batch = session.nextBatch(maxRows) ?: break
            val rows = try {
                writer.write(batch)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // The transaction rolled back; nothing of this batch is kept.
                throw ImportWriteFailure(batch.lastLine, error, session.summary())
            }
            session.acknowledge(rows)
            written += rows
            onProgress(
                ImportProgress(
                    written = written,
                    lastLine = batch.lastLine,
                    summary = session.summary(),
                ),
            )
            currentCoroutineContext().ensureActive()
        }
        return ImportOutcome.Finished(session.summary())
    }

    companion object {
        /** Rows per transaction: small enough to resume, large enough to be fast. */
        const val BATCH_ROWS: Int = 10_000
    }
}

/**
 * Room rejected a batch; the transaction was rolled back.
 *
 * [summary] is the Rust tally of the batches already committed, so the UI can
 * say how much was saved before the failure.
 */
class ImportWriteFailure(
    val lastLine: Int,
    cause: Exception,
    val summary: TransferSummary,
) : Exception(cause.message ?: "Gagal menulis data import", cause)
