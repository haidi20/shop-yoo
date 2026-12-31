package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferSendSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.io.files.Path
import shopyooexport.SHOPYOO_KIND_PERIOD
import shopyooexport.SHOPYOO_KIND_SNAPSHOT
import shopyooexport.SHOPYOO_OK
import shopyooexport.SHOPYOO_PRESET_ALL
import shopyooexport.SHOPYOO_PRESET_MONTH
import shopyooexport.SHOPYOO_PRESET_RANGE
import shopyooexport.SHOPYOO_PRESET_TODAY
import shopyooexport.SHOPYOO_PRESET_WEEK
import shopyooexport.ShopYooExportRequest
import shopyooexport.ShopYooExportResult
import shopyooexport.shop_yoo_export

/**
 * iOS [LanExportWriter]: Rust writes the JSONL straight to the cache path.
 *
 * iOS has no `ParcelFileDescriptor` to hand over, so Rust creates the file and
 * reports how many bytes it wrote; the cache then checks the size limit. The
 * Room database is opened read-only and nothing here writes to it.
 *
 * Cancellation is not wired into Rust yet: "Batal" during the export waits for
 * the current file to finish, and the cache then deletes it. The upload phase
 * and every other step still cancel immediately.
 */
@OptIn(ExperimentalForeignApi::class)
class IosLanExportWriter : LanExportWriter {

    override suspend fun write(
        source: TransferSendSource,
        target: Path,
        cancel: TransferCancelHandle,
    ): TransferExportResult = memScoped {
        val request = alloc<ShopYooExportRequest>()
        val result = alloc<ShopYooExportResult>()

        when (source) {
            is TransferSendSource.FullBackup -> {
                val options = source.request
                request.db_path = options.dbPath.cstr.ptr
                request.device_id = options.deviceId.cstr.ptr
                request.app_version = options.appVersion.cstr.ptr
                request.zone_id = "".cstr.ptr
                request.now_millis = options.nowMillis
                request.since_millis = options.sinceMillis
                request.kind = SHOPYOO_KIND_SNAPSHOT
                request.preset = SHOPYOO_PRESET_ALL
                request.include_logo = if (options.includeLogo) 1 else 0
                request.include_camera_config = if (options.includeCameraConfig) 1 else 0
            }

            is TransferSendSource.Period -> {
                val options = source.request
                request.db_path = options.dbPath.cstr.ptr
                request.device_id = options.deviceId.cstr.ptr
                request.app_version = options.appVersion.cstr.ptr
                request.zone_id = options.period.zoneId.cstr.ptr
                request.now_millis = options.nowMillis
                request.kind = SHOPYOO_KIND_PERIOD
                request.preset = options.period.preset.wireCode()
                request.start_epoch_day = options.period.startEpochDay ?: 0
                request.end_epoch_day = options.period.endEpochDay ?: 0
                request.has_start = if (options.period.startEpochDay != null) 1 else 0
                request.has_end = if (options.period.endEpochDay != null) 1 else 0
                request.include_logo = if (options.includeLogo) 1 else 0
                request.include_device_settings =
                    if (options.includeDeviceSettings) 1 else 0
                request.include_camera_config = if (options.includeCameraConfig) 1 else 0
            }
        }
        // `cstr` allocations live until this `memScoped` block ends, which is
        // after the call returns, so the pointers stay valid.
        request.out_path = target.toString().cstr.ptr
        result.code = SHOPYOO_OK

        val code = shop_yoo_export(request.ptr, result.ptr)
        if (code != SHOPYOO_OK) throw TransferFailure(code.userMessage())

        TransferExportResult(
            bytes = result.bytes.toLong(),
            lines = result.lines.toInt(),
            orders = result.orders.toInt(),
            sha256 = result.sha256.toKString(),
        )
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun ReportPreset.wireCode(): Int = when (this) {
    ReportPreset.Today -> SHOPYOO_PRESET_TODAY
    ReportPreset.Week -> SHOPYOO_PRESET_WEEK
    ReportPreset.Month -> SHOPYOO_PRESET_MONTH
    ReportPreset.Range -> SHOPYOO_PRESET_RANGE
    ReportPreset.All -> SHOPYOO_PRESET_ALL
}

/**
 * Indonesian sentence for a `SHOPYOO_*` status.
 *
 * The codes mirror `TransferError` on Android so both platforms show the same
 * wording: the sender only sees a sentence, never a Rust error name.
 */
private fun Int.userMessage(): String = when (this) {
    1 -> "Data warung tidak bisa dibaca"
    2 -> "Data sedang dipakai, coba lagi"
    3 -> "Perbarui aplikasi"
    4 -> "Data warung rusak"
    5 -> "Lokasi simpan tidak bisa dibuka"
    6 -> "Rentang terlalu panjang, perkecil rentangnya"
    7 -> "Terlalu banyak pesanan, perkecil rentangnya"
    else -> "Terjadi kesalahan internal"
}
