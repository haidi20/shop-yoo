package id.warung.monitor.feature.order.net

import id.warung.monitor.feature.order.domain.LanTransferProtocol
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * Streams a file from disk as the request body.
 *
 * Ktor's `LocalFileContent` only exists on the JVM, while the LAN backup may
 * be hundreds of megabytes, so the file is copied in chunks instead of being
 * loaded into memory. [onProgress] receives the running byte count after each
 * chunk; that is what drives the progress bar on both platforms, without the
 * JVM-only `BodyProgress` plugin.
 */
class PathUploadContent(
    private val path: Path,
    byteCount: Long,
    private val onProgress: (Long) -> Unit,
) : OutgoingContent.WriteChannelContent() {

    override val contentType: ContentType = ContentType.parse(LanTransferProtocol.MEDIA_TYPE)

    override val contentLength: Long = byteCount

    override suspend fun writeTo(channel: ByteWriteChannel) {
        var sent = 0L
        SystemFileSystem.source(path).buffered().use { source ->
            val buffer = ByteArray(CHUNK_BYTES)
            while (true) {
                val read = source.readAtMostTo(buffer, 0, buffer.size)
                if (read <= 0) break
                channel.writeFully(buffer, 0, read)
                sent += read
                onProgress(sent)
            }
        }
        channel.flush()
    }

    private companion object {
        /** 64 KiB keeps the copy fast without pinning a large buffer per upload. */
        const val CHUNK_BYTES: Int = 64 * 1024
    }
}
