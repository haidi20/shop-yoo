package id.warung.monitor.feature.order.sync

import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferPreview

/** Bytes produced by Rust plus the summary the engine uses for logging/tests. */
data class SyncExport(
    val bytes: ByteArray,
    val result: TransferExportResult,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncExport) return false
        return bytes.contentEquals(other.bytes) && result == other.result
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + result.hashCode()
}

/**
 * Bridge between the sync engine and the Rust transfer + Room write path.
 *
 * Rust remains the only place that formats, validates and decides LWW; Room
 * remains the only database writer. The production implementation lives in
 * `app`, where the cache directory and `ParcelFileDescriptor` exist.
 */
interface SyncTransferGateway {
    suspend fun exportChanges(request: TransferChangeExportRequest): SyncExport

    /**
     * Opens, previews with `UpdateIfNewer`, writes every batch through the
     * Room writer and returns the preview (including detected conflicts).
     */
    suspend fun applyChanges(bytes: ByteArray): TransferPreview
}
