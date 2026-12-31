package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferSendSource
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.write
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import shopyooexport.SHOPYOO_KIND_PERIOD
import shopyooexport.SHOPYOO_OK
import shopyooexport.ShopYooExportRequest
import shopyooexport.ShopYooPreviewResult
import shopyooexport.shop_yoo_export_preview

/**
 * iOS [TransferEngine]: the import half of the C ABI plus file-backed export.
 *
 * [export] and [exportChanges] take a `ParcelFileDescriptor`, which does not
 * exist here, so they fail loudly. The two paths iOS really uses are
 * [exportToPath] (the "Simpan berkas" sheet writes a local file, then offers
 * it through the share sheet) and [IosLanExportWriter] (the LAN sender writes
 * into its cache).
 *
 * [openImportBytes] copies the bytes into a private cache file and hands that
 * path to Rust. The session deletes the copy when it closes, so an aborted
 * import cannot leave a whole backup behind in `tmp/`.
 */
@OptIn(ExperimentalForeignApi::class)
class IosTransferEngine : TransferEngine {

    /**
     * Counts the rows of a period export.
     *
     * Rust answers this without writing anything, so the sheet shows real
     * numbers before the cashier picks where the file goes.
     */
    override fun previewExport(request: TransferExportRequest): TransferExportPreview =
        memScoped {
            val source = alloc<ShopYooExportRequest>()
            source.db_path = request.dbPath.cstr.ptr
            source.device_id = request.deviceId.cstr.ptr
            source.app_version = request.appVersion.cstr.ptr
            source.zone_id = request.period.zoneId.cstr.ptr
            source.now_millis = request.nowMillis
            source.kind = SHOPYOO_KIND_PERIOD
            source.preset = request.period.preset.wireCode()
            source.format = request.format.wireCode()
            source.start_epoch_day = request.period.startEpochDay ?: 0
            source.end_epoch_day = request.period.endEpochDay ?: 0
            source.has_start = if (request.period.startEpochDay != null) 1 else 0
            source.has_end = if (request.period.endEpochDay != null) 1 else 0
            source.include_logo = if (request.includeLogo) 1 else 0
            source.include_device_settings = if (request.includeDeviceSettings) 1 else 0
            source.include_camera_config = if (request.includeCameraConfig) 1 else 0

            val out = alloc<ShopYooPreviewResult>()
            val code = shop_yoo_export_preview(source.ptr, out.ptr)
            if (code != SHOPYOO_OK) throw TransferFailure(shopYooStatusMessage(code))
            TransferExportPreview(
                orders = out.orders.toInt(),
                items = out.items.toInt(),
                products = out.products.toInt(),
                purchases = out.purchases.toInt(),
                estimatedBytes = out.estimated_bytes.toLong(),
            )
        }

    /**
     * Writes the export into [path], which the platform owns.
     *
     * Shares the LAN sender's writer, so the period export here and the one
     * "Kirim" produces are the same bytes; Rust creates and truncates the
     * file itself because iOS hands out no descriptor.
     */
    override fun exportToPath(
        request: TransferExportRequest,
        path: String,
        cancel: TransferCancelHandle,
    ): TransferExportResult = runBlocking {
        IosLanExportWriter().write(
            source = TransferSendSource.Period(request),
            target = Path(path),
            cancel = cancel,
        )
    }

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
        TransferFailure("$action belum tersedia di iOS. Gunakan menu Simpan berkas atau Kirim.")
}
