package id.warung.monitor.feature.order.data

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * Import size cap, mirroring `report-engine::transfer::MAX_IMPORT_BYTES`.
 *
 * In `commonMain` because both the SAF copy and the LAN receiver enforce it.
 */
const val MAX_IMPORT_BYTES: Long = 2L * 1024L * 1024L * 1024L

/** A body copied into the receiver's cache, waiting for Rust to open it. */
data class LanReceiveCacheFile(val path: Path)

/**
 * Creates and deletes the temporary files of the LAN receiver.
 *
 * Common code cannot call `File.createTempFile`, so names come from a counter:
 * a second upload in one session gets its own name, and a stale file from a
 * crashed process is reused only after the counter wraps, which cannot happen
 * in one screen lifetime.
 */
class LanReceiveCacheFiles(private val directory: Path) {

    private var sequence = 0L

    init {
        SystemFileSystem.createDirectories(directory)
    }

    /** Creates an empty `.jsonl` file the body will be copied into. */
    fun create(): LanReceiveCacheFile {
        val next = Path(directory, "lan-in-${++sequence}.jsonl")
        SystemFileSystem.sink(next).close()
        return LanReceiveCacheFile(next)
    }

    /** Size on disk, useful for diagnostics and tests. */
    fun size(file: LanReceiveCacheFile): Long =
        SystemFileSystem.metadataOrNull(file.path)?.size ?: 0L

    fun exists(file: LanReceiveCacheFile): Boolean = SystemFileSystem.exists(file.path)

    /** Removes the file; a missing file is not an error. */
    fun delete(file: LanReceiveCacheFile) {
        if (SystemFileSystem.exists(file.path)) {
            SystemFileSystem.delete(file.path)
        }
    }
}
