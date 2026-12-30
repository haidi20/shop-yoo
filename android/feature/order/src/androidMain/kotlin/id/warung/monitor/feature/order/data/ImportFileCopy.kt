package id.warung.monitor.feature.order.data

import java.io.File
import java.io.InputStream

/** Import size cap, mirroring `report-engine::transfer::MAX_IMPORT_BYTES`. */
const val MAX_IMPORT_BYTES: Long = 2L * 1024L * 1024L * 1024L

/** Raised when a picked document exceeds [MAX_IMPORT_BYTES]. */
class ImportFileTooLarge : Exception("File terlalu besar (maksimal 2 GB)")

/**
 * Copies a picked document into [target], refusing anything above [limit].
 *
 * A SAF provider may stream an endless or hostile document, so the copy is
 * bounded while it runs instead of trusting the reported size: nothing larger
 * than the parser's own cap ever reaches the cache.
 *
 * @return number of bytes copied.
 * @throws ImportFileTooLarge when the stream passes [limit]; [target] is then
 * left with more than [limit] bytes and the caller deletes it.
 */
fun copyImportTo(file: File, input: InputStream, limit: Long = MAX_IMPORT_BYTES): Long {
    var copied = 0L
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    file.outputStream().use { output ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            copied += read
            if (copied > limit) throw ImportFileTooLarge()
            output.write(buffer, 0, read)
        }
    }
    return copied
}
