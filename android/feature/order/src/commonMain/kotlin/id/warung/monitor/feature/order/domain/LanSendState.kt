package id.warung.monitor.feature.order.domain

/**
 * Screen state of the "Kirim" tab, driven by the sender controller.
 *
 * Kept out of Compose so the happy path and every refusal can be tested with
 * a plain state machine: the screen only renders this and forwards taps.
 */
sealed interface LanSendState {
    /** Waiting for the cashier to find a receiver. */
    data class Idle(
        val peers: List<LanDiscovery.Peer> = emptyList(),
        val searching: Boolean = false,
        val error: String? = null,
    ) : LanSendState

    /** A receiver was picked; the cashier types the code shown there. */
    data class Paired(
        val peer: LanDiscovery.Peer,
        val typedCode: String = "",
        val error: String? = null,
        val connecting: Boolean = false,
    ) : LanSendState

    /** Exporting the JSONL backup into the app cache. */
    data class Exporting(val peer: LanDiscovery.Peer) : LanSendState

    /** Uploading the export; [sent] and [total] drive the progress bar. */
    data class Uploading(
        val peer: LanDiscovery.Peer,
        val fileName: String,
        val sent: Long,
        val total: Long,
    ) : LanSendState

    /** The receiver accepted and previewed the file. */
    data class Done(
        val peer: LanDiscovery.Peer,
        val bytes: Long,
        val lines: Int,
        val insert: Int,
        val update: Int,
        val skip: Int,
        val errorRows: Int,
    ) : LanSendState

    /** The transfer failed; [retryable] offers "Coba lagi". */
    data class Failed(
        val peer: LanDiscovery.Peer?,
        val message: String,
        val retryable: Boolean = true,
    ) : LanSendState
}

/**
 * Filters a typed pairing code to exactly six digits.
 *
 * The "Hubungkan" button stays disabled otherwise; the same rule lives in
 * [LanTransferProtocol] so the sender and the receiver cannot drift.
 */
fun LanSendState.Paired.withCodeInput(text: String): LanSendState.Paired {
    val digits = text.filter { it in '0'..'9' }.take(LanTransferProtocol.CODE_LENGTH)
    val complete = digits.length == LanTransferProtocol.CODE_LENGTH
    return copy(typedCode = digits, error = if (complete) null else error)
}

/** True when "Hubungkan" may be pressed. */
val LanSendState.Paired.canConnect: Boolean
    get() = LanTransferProtocol.isValidPairingCode(typedCode) && !connecting

/** Progress fraction in `0f..1f` for the upload bar. */
fun LanSendState.Uploading.fraction(): Float =
    if (total <= 0L) 0f else (sent.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
