package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferSendSource
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** A JSONL backup waiting in the cache for the LAN sender to upload. */
data class LanExportFile(
    val path: Path,
    val name: String,
    val result: TransferExportResult,
) {
    /** Removes the cached backup after upload or when the screen closes. */
    fun delete(): Boolean = runCatching {
        if (SystemFileSystem.exists(path)) SystemFileSystem.delete(path)
    }.isSuccess
}

/**
 * Writes whatever [write] produces into a fresh cache file.
 *
 * Which Rust call runs is decided by [TransferSendSource]: the whole-database
 * snapshot is `export_changes(0)` and the period option is the report export,
 * the same export the SAF "Simpan" flow uses. JSONL is forced because the
 * receiver imports the file, and CSV cannot be imported back.
 *
 * The export goes to a `.part` file and is renamed only after the writer
 * reports success, so an upload can never pick up a truncated file. Any
 * failure (cancel, missing engine, too large for the receiver) deletes the
 * partial file.
 *
 * Common code cannot hand a file descriptor to Rust, so the platform writer
 * receives a path: Android opens a `ParcelFileDescriptor` on it, iOS passes
 * the path to `export_changes`.
 */
class LanExportCache(
    private val directory: Path,
    private val write: LanExportWriter,
    private val maxBytes: Long = MAX_IMPORT_BYTES,
) {

    private var sequence = 0L

    suspend fun prepare(
        source: TransferSendSource,
        cancel: TransferCancelHandle,
    ): LanExportFile {
        SystemFileSystem.createDirectories(directory)
        val name = "lan-export-${++sequence}.jsonl"
        val part = Path(directory, name + PART_SUFFIX)
        val target = Path(directory, name)
        try {
            val result = write.write(source, part, cancel)
            if (result.bytes > maxBytes) {
                throw TransferFailure("Berkas terlalu besar untuk dikirim (maksimal 2 GB)")
            }
            SystemFileSystem.atomicMove(part, target)
            return LanExportFile(path = target, name = name, result = result)
        } catch (error: Throwable) {
            deleteQuietly(part)
            throw error
        }
    }

    private fun deleteQuietly(path: Path) {
        runCatching {
            if (SystemFileSystem.exists(path)) SystemFileSystem.delete(path)
        }
    }

    private companion object {
        /** `.jsonl` is only reachable after the rename; a part file never looks ready. */
        const val PART_SUFFIX = ".part"
    }
}

/**
 * Platform half of [LanExportCache]: turns a [TransferSendSource] into bytes.
 *
 * Android streams through a `ParcelFileDescriptor` opened on [target]; iOS
 * gives the path to `report-ffi`. Implementations must delete a partial file
 * on failure so the cache never keeps a truncated backup.
 */
fun interface LanExportWriter {
    suspend fun write(
        source: TransferSendSource,
        target: Path,
        cancel: TransferCancelHandle,
    ): TransferExportResult
}
