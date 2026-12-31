package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.Foundation.NSFileManager
import shopyooimport.SHOPYOO_OK
import shopyooimport.SHOPYOO_POLICY_REPLACE_ALL
import shopyooimport.SHOPYOO_POLICY_SKIP_EXISTING
import shopyooimport.SHOPYOO_POLICY_UPDATE_IF_NEWER
import shopyooimport.shop_yoo_import_acknowledge
import shopyooimport.shop_yoo_import_close
import shopyooimport.shop_yoo_import_free
import shopyooimport.shop_yoo_import_next_batch
import shopyooimport.shop_yoo_import_open
import shopyooimport.shop_yoo_import_preview
import shopyooimport.shop_yoo_import_summary

/**
 * iOS [ImportSession]: a handle into the Rust import registry.
 *
 * The file is parsed and its footer verified when the handle is opened, so a
 * truncated download never reaches the preview. The database is only read,
 * never written; Room writes the batches this session hands out.
 *
 * Rows travel as JSON and are decoded by [parseImportBatch], so a moved column
 * fails here instead of silently writing the next field's value into Room.
 * Closing twice is a no-op, because a screen teardown can run `close` twice.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosImportSession private constructor(
    private var handle: Long,
    /** Cache file owned by this session; deleted when it closes. */
    private val ownedPath: String? = null,
) : ImportSession {

    /** Cache copy this session owns and will delete; `null` for caller files. */
    internal val ownedCachePath: String? get() = ownedPath

    override fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview {
        val json = readJson { out ->
            shop_yoo_import_preview(handle, dbPath, policy.wireCode(), out)
        }
        return parseImportPreview(json)
    }

    override fun nextBatch(maxRows: Int): TransferBatch? = memScoped {
        val out = alloc<CPointerVar<ByteVar>>()
        val hasBatch = alloc<IntVar>()
        hasBatch.value = 0
        out.value = null
        val code = shop_yoo_import_next_batch(handle, maxRows.toUInt(), hasBatch.ptr, out.ptr)
        check(code)
        if (hasBatch.value == 0) null else parseImportBatch(take(out))
    }

    override fun acknowledge(rows: Int) {
        check(shop_yoo_import_acknowledge(handle, rows.toUInt()))
    }

    override fun summary(): TransferSummary =
        parseImportSummary(readJson { out -> shop_yoo_import_summary(handle, out) })

    override fun close() {
        if (handle == CLOSED) return
        val code = shop_yoo_import_close(handle)
        handle = CLOSED
        ownedPath?.let { path -> runCatching { NSFileManager.defaultManager.removeItemAtPath(path, error = null) } }
        if (code != SHOPYOO_OK) throw TransferFailure(shopYooStatusMessage(code))
    }

    companion object {
        private const val CLOSED = -1L

        /**
         * Opens a backup already copied into the cache; nothing is written.
         *
         * [deleteOnClose] is for a file this module created from memory: the
         * cache copy lives exactly as long as the session, so a failed import
         * cannot leave a full backup behind.
         */
        fun open(path: String, deleteOnClose: Boolean = false): IosImportSession = memScoped {
            val handle = alloc<LongVar>()
            handle.value = 0L
            val code = shop_yoo_import_open(path, handle.ptr)
            if (code != SHOPYOO_OK) throw TransferFailure(shopYooStatusMessage(code))
            val opened = handle.value
            if (opened == 0L) throw TransferFailure("Sesi impor tidak bisa dibuka")
            IosImportSession(opened, ownedPath = path.takeIf { deleteOnClose })
        }

        private fun TransferConflictPolicy.wireCode(): Int = when (this) {
            TransferConflictPolicy.SkipExisting -> SHOPYOO_POLICY_SKIP_EXISTING
            TransferConflictPolicy.UpdateIfNewer -> SHOPYOO_POLICY_UPDATE_IF_NEWER
            TransferConflictPolicy.ReplaceAll -> SHOPYOO_POLICY_REPLACE_ALL
        }

        private fun check(code: Int) {
            if (code != SHOPYOO_OK) throw TransferFailure(shopYooStatusMessage(code))
        }

        /** Runs a call that hands back JSON, then decodes it after the copy. */
        private inline fun readJson(
            call: (kotlinx.cinterop.CPointer<kotlinx.cinterop.CPointerVar<ByteVar>>) -> Int,
        ): String = memScoped {
            val out = alloc<CPointerVar<ByteVar>>()
            out.value = null
            check(call(out.ptr))
            take(out)
        }

        /**
         * Copies the string out, then frees the Rust allocation.
         *
         * `free` runs in `finally` so a decode failure does not leak; the copy
         * happens before it for the same reason.
         */
        private fun take(out: kotlinx.cinterop.CPointerVar<ByteVar>): String {
            val pointer = out.value ?: throw TransferFailure("Rust tidak mengirim data")
            return try {
                pointer.toKString()
            } finally {
                shop_yoo_import_free(pointer)
                out.value = null
            }
        }
    }
}
