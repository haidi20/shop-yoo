package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.PlatformLock
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Receiver rules shared by every LAN transport.
 *
 * The HTTP server (Ktor on Android, Network.framework on iOS) owns sockets,
 * pairing text, and the body copy. Everything after the bytes are on disk
 * lives here: opening the file in Rust, previewing it, keeping exactly one
 * pending upload, re-previewing when the policy changes, and publishing the
 * screen state. [F] is the platform file handle, so `commonMain` never needs
 * `java.io.File` and the same rules run on Kotlin/Native.
 *
 * One instance lives as long as the "Terima" screen is open; the pairing
 * object it receives is the same one the transport authorizes against.
 */
class LanReceiveEnvelope<F>(
    private val repository: TransferImportSource,
    private val dbPath: String,
    private val pairing: LanPairingState,
    private val pathOf: (F) -> String,
    private val deleteFile: (F) -> Unit,
) {

    /** A verified upload waiting for the cashier's "Impor". */
    data class Pending<F>(
        val preview: TransferPreview,
        val policy: TransferConflictPolicy,
        val source: String,
        val file: F,
        val session: ImportSession,
    )

    private val mutableState = MutableStateFlow<LanReceiveState>(LanReceiveState.Closed)
    private val lock = PlatformLock()

    /**
     * Serializes previews. Rust already guards the session with a mutex; this
     * gate keeps the publish order matching the tap order, so a slower earlier
     * preview cannot overwrite a newer policy on the screen.
     */
    private val previewGate = Mutex()

    /** Only the most recent re-preview may publish its result. */
    private var repreviewSeq = 0L
    private var pending: Pending<F>? = null

    val state: StateFlow<LanReceiveState> = mutableState.asStateFlow()

    /** The upload the cashier may import now; null when nothing is waiting. */
    fun pendingUpload(): Pending<F>? = lock.withLock { pending }

    /**
     * Issues a fresh code and shows it.
     *
     * [dropPending] is only true for an explicit "Kode baru"/"Terima lagi": a
     * new code starts a new session, so a file still waiting for the previous
     * code is dropped instead of refusing the next sender with `409 busy`.
     */
    fun newCode(dropPending: Boolean = false) {
        lock.withLock {
            if (dropPending) {
                pending?.let(::releaseLocked)
                pending = null
                repreviewSeq += 1
            }
        }
        val snapshot = pairing.issueCode()
        mutableState.value = LanReceiveState.Waiting(snapshot.code, snapshot.expiresAtMillis)
    }

    /** Re-shows the current code, e.g. after a broken upload was discarded. */
    fun showWaiting() {
        val snapshot = pairing.snapshot()
        mutableState.value = LanReceiveState.Waiting(snapshot.code, snapshot.expiresAtMillis)
    }

    /** No listener will accept anything until a new code is issued. */
    fun close() {
        mutableState.value = LanReceiveState.Closed
    }

    /** Ends the session and forgets the token, file, and pending session. */
    fun pause() {
        pairing.close()
        lock.withLock {
            pending?.let(::releaseLocked)
            pending = null
        }
        mutableState.value = LanReceiveState.Closed
    }

    /** A body reached the cache; the screen shows the copy in progress. */
    fun markUploading() {
        mutableState.value = LanReceiveState.Uploading
    }

    /**
     * Opens [file] in Rust and previews it; `null` on success.
     *
     * The returned error is the wire payload the transport answers with. Every
     * failure discards the file and releases the upload slot, because a
     * half-validated session must never be importable.
     */
    suspend fun acceptUpload(
        file: F,
        policy: TransferConflictPolicy,
        source: String,
    ): ReceiveUploadFailure? {
        val session = try {
            repository.openImport(pathOf(file))
                ?: throw TransferFailure("Mesin laporan tidak tersedia")
        } catch (error: Exception) {
            deleteFile(file)
            pairing.clearUpload()
            val message = error.message ?: "Berkas tidak bisa dibaca"
            mutableState.value = LanReceiveState.Failed(message)
            return ReceiveUploadFailure(ReceiveUploadFailure.BAD_FILE, message)
        }
        val preview = try {
            repository.preview(session, dbPath, policy)
        } catch (error: Exception) {
            runCatching { session.close() }
            deleteFile(file)
            pairing.clearUpload()
            val message = error.message ?: "Berkas tidak bisa dibaca"
            mutableState.value = LanReceiveState.Failed(message)
            return ReceiveUploadFailure(ReceiveUploadFailure.BAD_FILE, message)
        }
        lock.withLock {
            pending = Pending(preview, policy, source, file, session)
        }
        mutableState.value = LanReceiveState.Ready(preview, policy, source)
        return null
    }

    /** Deletes the cache file and closes the Rust session after an import. */
    fun release(upload: Pending<F>) {
        lock.withLock {
            if (pending === upload) pending = null
            releaseLocked(upload)
        }
    }

    /** Publishes the import tally; the token is spent and cannot upload again. */
    fun markDone(insert: Int, update: Int, skip: Int, error: Int) {
        lock.withLock { pairing.revoke() }
        mutableState.value = LanReceiveState.Done(insert, update, skip, error)
    }

    /** The listener itself broke; nothing is waiting afterwards. */
    fun markFailed(message: String) {
        mutableState.value = LanReceiveState.Failed(message)
    }

    /**
     * The import could not be written; the preview stays on screen with the
     * error so the cashier can retry instead of re-sending the file.
     */
    fun markImportFailed(message: String) {
        val upload = lock.withLock { pending } ?: return
        mutableState.value = LanReceiveState.Ready(
            preview = upload.preview,
            policy = upload.policy,
            source = upload.source,
            importError = message,
        )
    }

    /**
     * Recomputes the preview under a new conflict policy.
     *
     * Only the preview changes: the file, the session, and the token stay
     * untouched. On failure the pending upload is released and the screen
     * shows the error.
     */
    suspend fun repreview(policy: TransferConflictPolicy): TransferPreview? {
        val sequence = lock.withLock { ++repreviewSeq }
        return previewGate.withLock {
            val upload = lock.withLock { pending } ?: return@withLock null
            // A quick second tap must not let the earlier, slower preview
            // overwrite the newer policy once it finishes.
            if (sequence != lock.withLock { repreviewSeq }) return@withLock null
            val preview = try {
                repository.preview(upload.session, dbPath, policy)
            } catch (error: Exception) {
                release(upload)
                lock.withLock { pairing.revoke() }
                mutableState.value = LanReceiveState.Failed(
                    error.message ?: "Berkas tidak bisa dibaca",
                )
                return@withLock null
            }
            val upToDate = lock.withLock {
                val stillCurrent = sequence == repreviewSeq
                if (stillCurrent && pending === upload) {
                    pending = upload.copy(preview = preview, policy = policy)
                }
                stillCurrent
            }
            if (upToDate) {
                mutableState.value = LanReceiveState.Ready(preview, policy, upload.source)
            }
            preview
        }
    }

    private fun releaseLocked(upload: Pending<F>) {
        runCatching { upload.session.close() }
        deleteFile(upload.file)
    }
}

/** A rejected upload, already shaped as the wire error the sender expects. */
data class ReceiveUploadFailure(
    val code: String,
    val message: String,
) {
    companion object {
        const val BAD_FILE = "bad_file"
    }
}
