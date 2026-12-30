package id.warung.monitor.feature.order.data

import android.os.ParcelFileDescriptor
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferFormat
import id.warung.monitor.feature.order.domain.TransferSendSource
import java.io.File

/** A JSONL backup waiting in the cache for the LAN sender to upload. */
data class LanExportFile(
    val file: File,
    val result: TransferExportResult,
) {
    /** Removes the cached backup after upload or when the screen closes. */
    fun delete(): Boolean = file.delete()
}

/**
 * Writes the LAN backup to a private cache file.
 *
 * Which Rust call runs depends on [TransferSendSource]: the whole-database
 * snapshot is `export_changes(0)` and the period option is `export_data`, the
 * same export the SAF "Simpan" flow uses. JSONL is forced because the receiver
 * imports the file, and CSV cannot be imported back. The export is written to
 * a `.part` file and renamed only when Rust reports success, so an upload can
 * never pick up a truncated file. Any failure (cancel, missing engine, too
 * large for the receiver) deletes the partial file.
 */
class LanExportCache(
    private val cacheDir: File,
    private val openTarget: (File) -> ParcelFileDescriptor = ::openCacheFile,
) {

    suspend fun prepare(
        repository: ReportTransferRepository,
        source: TransferSendSource,
        cancel: TransferCancelHandle,
    ): LanExportFile {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw TransferFailure("Gagal menyiapkan folder kirim")
        }
        val part = File.createTempFile(PREFIX, READY_SUFFIX + PART_SUFFIX, cacheDir)
        try {
            val result = openTarget(part).use { descriptor ->
                val fd = descriptor.fd.toLong()
                when (source) {
                    is TransferSendSource.FullBackup ->
                        repository.exportChanges(source.request, fd, cancel)

                    is TransferSendSource.Period ->
                        repository.export(
                            source.request.copy(format = TransferFormat.Jsonl),
                            fd,
                            cancel,
                        )
                } ?: throw TransferFailure("Mesin laporan tidak tersedia")
            }
            if (result.bytes > MAX_IMPORT_BYTES) {
                throw TransferFailure("Berkas terlalu besar untuk dikirim (maksimal 2 GB)")
            }
            val target = File(cacheDir, part.name.removeSuffix(PART_SUFFIX))
            if (!part.renameTo(target)) {
                throw TransferFailure("Gagal menyiapkan berkas kirim")
            }
            return LanExportFile(file = target, result = result)
        } catch (error: Throwable) {
            part.delete()
            throw error
        }
    }

    private companion object {
        const val PREFIX = "lan-export-"

        /** `.jsonl` is only reachable after the rename; a part file never looks ready. */
        const val READY_SUFFIX = ".jsonl"

        const val PART_SUFFIX = ".part"
    }
}

private fun openCacheFile(file: File): ParcelFileDescriptor =
    ParcelFileDescriptor.open(
        file,
        ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_READ_WRITE or
            ParcelFileDescriptor.MODE_TRUNCATE,
    )
