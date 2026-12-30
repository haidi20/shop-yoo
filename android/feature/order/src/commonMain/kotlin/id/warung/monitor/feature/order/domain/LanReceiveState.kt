package id.warung.monitor.feature.order.domain

/**
 * What the "Terima" screen shows while the listener runs.
 *
 * Lives in `commonMain` so Android and the iOS receiver render the same states.
 */
sealed interface LanReceiveState {
    /** Waiting for the sender; [code] is displayed large. */
    data class Waiting(val code: String, val expiresAtMillis: Long) : LanReceiveState

    /** A body is being copied into the cache. */
    data object Uploading : LanReceiveState

    /**
     * Rust accepted the file; the cashier chooses the policy and imports.
     *
     * [importError] is set when a write failed mid-import. The file stays
     * pending on purpose: committed batches are idempotent upserts and the
     * session continues from the acknowledged prefix, so "Impor lagi" is safe.
     */
    data class Ready(
        val preview: TransferPreview,
        val policy: TransferConflictPolicy,
        val source: String,
        val importError: String? = null,
    ) : LanReceiveState

    /** The import finished; the token is revoked and the code is used up. */
    data class Done(
        val insert: Int,
        val update: Int,
        val skip: Int,
        val error: Int,
    ) : LanReceiveState

    /** The last attempt failed; the sender may retry without re-pairing. */
    data class Failed(val message: String) : LanReceiveState

    /** Too many wrong codes or the screen left; the listener is gone. */
    data object Closed : LanReceiveState
}
