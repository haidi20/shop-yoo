package id.warung.monitor.feature.order.data

import android.os.ParcelFileDescriptor
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferFormat
import id.warung.monitor.feature.order.domain.TransferSendSource
import java.io.File
import kotlinx.io.files.Path

/**
 * Android [LanExportWriter]: Rust streams into a `ParcelFileDescriptor`.
 *
 * `core-ffi` exports to a descriptor, not a path, because the SAF "Simpan"
 * flow already owns one. The LAN cache creates the `.part` file first and
 * opens it here; the descriptor is closed before Rust's summary is returned,
 * so the rename that follows sees the full file on disk.
 */
class FdLanExportWriter(
    private val repository: ReportTransferRepository,
    private val open: (File) -> ParcelFileDescriptor = ::openWriteOnly,
) : LanExportWriter {

    override suspend fun write(
        source: TransferSendSource,
        target: Path,
        cancel: TransferCancelHandle,
    ): TransferExportResult = open(File(target.toString())).use { descriptor ->
        val fd = descriptor.fd.toLong()
        val result = when (source) {
            is TransferSendSource.FullBackup ->
                repository.exportChanges(source.request, fd, cancel)

            is TransferSendSource.Period ->
                repository.export(
                    source.request.copy(format = TransferFormat.Jsonl),
                    fd,
                    cancel,
                )
        }
        result ?: throw TransferFailure("Mesin laporan tidak tersedia")
    }

    private companion object {
        fun openWriteOnly(file: File): ParcelFileDescriptor =
            ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_TRUNCATE,
            )
    }
}
