package id.warung.monitor.drive

import android.content.Context
import android.os.ParcelFileDescriptor
import dagger.hilt.android.qualifiers.ApplicationContext
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.sync.SyncExport
import id.warung.monitor.feature.order.sync.SyncTransferGateway
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Production [SyncTransferGateway]: Rust writes/reads the JSONL bytes and
 * decides LWW; [TransferWriter] remains the only Room writer.
 */
class RustSyncTransferGateway(
    private val engine: TransferEngine,
    private val writer: TransferWriter,
    @param:ApplicationContext private val context: Context,
    private val dbPath: String,
) : SyncTransferGateway {

    override suspend fun exportChanges(request: TransferChangeExportRequest): SyncExport =
        withContext(Dispatchers.IO) {
            val file = File.createTempFile("sync-export-", ".jsonl", context.cacheDir)
            val cancel = engine.newCancelHandle()
            val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) cancel.cancel()
            }
            try {
                val result = ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_TRUNCATE or
                        ParcelFileDescriptor.MODE_CREATE,
                ).use { descriptor ->
                    engine.exportChanges(request, descriptor.fd.toLong(), cancel)
                }
                SyncExport(bytes = file.readBytes(), result = result)
            } finally {
                cancellation?.dispose()
                file.delete()
            }
        }

    override suspend fun applyChanges(bytes: ByteArray): TransferPreview =
        withContext(Dispatchers.IO) {
            engine.openImportBytes(bytes).use { session ->
                val preview = session.preview(dbPath, TransferConflictPolicy.UpdateIfNewer)
                if (preview.errors.isNotEmpty() || preview.counts.error > 0) {
                    return@withContext preview
                }
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val batch = session.nextBatch(BATCH_ROWS) ?: break
                    val written = writer.write(batch)
                    session.acknowledge(written)
                }
                preview
            }
        }

    private companion object {
        const val BATCH_ROWS = 10_000
    }
}
