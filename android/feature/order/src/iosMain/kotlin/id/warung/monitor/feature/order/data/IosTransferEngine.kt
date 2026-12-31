package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.write
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * iOS [TransferEngine]: the import half of the C ABI plus a file-backed bridge
 * for senders that already hold bytes.
 *
 * Export on iOS never goes through [export]/[exportChanges]: those take a
 * `ParcelFileDescriptor`, which does not exist here. The LAN sender writes
 * through [IosLanExportWriter] and the SAF "Simpan" flow is Android-only, so
 * the two methods fail loudly instead of pretending to work.
 *
 * [openImportBytes] copies the bytes into a private cache file and hands that
 * path to Rust. The session deletes the copy when it closes, so an aborted
 * import cannot leave a whole backup behind in `tmp/`.
 */
class IosTransferEngine : TransferEngine {

    override fun previewExport(request: TransferExportRequest): TransferExportPreview =
        throw unsupported("Pratinjau ekspor")

    override fun export(
        request: TransferExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult = throw unsupported("Ekspor ke berkas")

    override fun exportChanges(
        request: TransferChangeExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult = throw unsupported("Ekspor snapshot")

    override fun openImport(path: String): ImportSession = IosImportSession.open(path)

    override fun openImportBytes(bytes: ByteArray): ImportSession {
        val directory = Path(NSTemporaryDirectory(), "shop-yoo-import")
        SystemFileSystem.createDirectories(directory)
        val path = Path(directory, "in-${NSUUID().UUIDString}.jsonl")
        SystemFileSystem.sink(path).buffered().use { sink -> sink.write(bytes) }
        return try {
            IosImportSession.open(path.toString(), deleteOnClose = true)
        } catch (error: Throwable) {
            runCatching { SystemFileSystem.delete(path) }
            throw error
        }
    }

    private fun unsupported(action: String) =
        TransferFailure("$action belum tersedia di iOS. Gunakan menu Kirim.")
}
