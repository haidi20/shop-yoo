package id.warung.monitor.feature.order.domain

/**
 * Pairing and token bookkeeping for one receive session.
 *
 * Pure Kotlin so the rules can be tested on the host without Android: the
 * caller supplies the clock and the two random sources. One instance lives as
 * long as the "Terima" screen is open; closing the screen discards it, which
 * is also how the token and the code are forgotten (they never touch disk).
 *
 * Every transition runs under one lock: the Ktor server answers on several
 * threads while the UI reads the snapshot.
 */
class LanPairingState(
    private val now: () -> Long,
    private val newCode: () -> String,
    private val newToken: () -> String,
) {

    /** What the receiver screen shows right now. */
    data class Snapshot(
        val code: String,
        val expiresAtMillis: Long,
        val attemptsLeft: Int,
        val codeExpired: Boolean,
        val paired: Boolean,
        val closed: Boolean,
        val uploaded: Boolean,
    )

    /** Outcome of one `POST /v1/pair`. */
    sealed interface PairResult {
        /** The code matched; the sender may upload with [token]. */
        data class Paired(val token: String, val expiresAtMillis: Long) : PairResult

        /** Wrong code; [attemptsLeft] before the listener closes. */
        data class Wrong(val attemptsLeft: Int) : PairResult

        /** The code aged out; the screen must issue a new one. */
        data object Expired : PairResult

        /** Too many wrong codes; the listener is closing. */
        data object Closed : PairResult
    }

    private val lock = PlatformLock()
    private var code = ""
    private var issuedAtMillis = 0L
    private var attempts = 0
    private var token: String? = null
    private var uploaded = false
    private var closed = false

    /**
     * Shows a fresh code and resets the attempt counter.
     *
     * Also reopens a session that was closed by three wrong codes: "Terima
     * lagi" on the screen must produce a code the next sender can actually
     * pair with, not a listener that refuses every attempt.
     */
    fun issueCode(): Snapshot = lock.withLock {
        code = newCode()
        issuedAtMillis = now()
        attempts = 0
        token = null
        uploaded = false
        closed = false
        snapshotLocked()
    }

    fun snapshot(): Snapshot = lock.withLock { snapshotLocked() }

    /** True once the listener must stop accepting connections. */
    val isClosed: Boolean get() = lock.withLock { closed }

    /**
     * Checks a typed code.
     *
     * The last allowed wrong code closes the session: [FAILED_ATTEMPTS_LIMIT]
     * is enforced here so the server and the tests cannot disagree.
     */
    fun pair(candidate: String, atMillis: Long = now()): PairResult =
        lock.withLock { pairLocked(candidate, atMillis) }

    private fun pairLocked(candidate: String, atMillis: Long): PairResult {
        if (closed) return PairResult.Closed
        val issued = issuedAtMillis
        if (isPastTtl(issued, atMillis)) return PairResult.Expired
        if (!LanTransferProtocol.isValidPairingCode(candidate) || candidate != code) {
            attempts += 1
            if (attempts >= LanTransferProtocol.MAX_PAIR_ATTEMPTS) {
                closed = true
                return PairResult.Closed
            }
            return PairResult.Wrong(attemptsLeft = LanTransferProtocol.MAX_PAIR_ATTEMPTS - attempts)
        }
        val issuedToken = newToken()
        token = issuedToken
        uploaded = false
        return PairResult.Paired(
            issuedToken,
            expiresAtMillis = issued + LanTransferProtocol.CODE_TTL_MILLIS,
        )
    }

    /**
     * True when [authorization] may call an upload or preview endpoint.
     *
     * Accepts `Bearer <token>` only; the comparison is a plain equality over
     * a 256-bit value, and a used token is gone, not just flagged.
     */
    fun authorize(authorization: String?): Boolean = lock.withLock {
        val expected = token
        val presented = authorization
            ?.trim()
            ?.takeIf { it.startsWith(BEARER_PREFIX, ignoreCase = true) }
            ?.substring(BEARER_PREFIX.length)
            ?.trim()
        expected != null && presented == expected
    }

    /**
     * Claims the single upload slot; false when a file is already waiting.
     *
     * The slot is released by [clearUpload] on failure, so a broken transfer
     * can be retried with the same session, but a successful upload can only
     * be replaced by pairing again.
     */
    fun claimUpload(): Boolean = lock.withLock {
        val available = token != null && !uploaded
        if (available) uploaded = true
        available
    }

    fun clearUpload() = lock.withLock {
        uploaded = false
    }

    /** Drops the token; both endpoints answer 401 afterwards. */
    fun revoke() = lock.withLock {
        token = null
        uploaded = false
    }

    /** Closes the session after too many wrong codes or when the screen leaves. */
    fun close() = lock.withLock {
        closed = true
        token = null
        uploaded = false
    }

    private fun snapshotLocked(): Snapshot = Snapshot(
        code = code,
        expiresAtMillis = issuedAtMillis + LanTransferProtocol.CODE_TTL_MILLIS,
        attemptsLeft = (LanTransferProtocol.MAX_PAIR_ATTEMPTS - attempts).coerceAtLeast(0),
        codeExpired = isPastTtl(issuedAtMillis, now()),
        paired = token != null,
        closed = closed,
        uploaded = uploaded,
    )

    private fun isPastTtl(issued: Long, atMillis: Long): Boolean =
        LanTransferProtocol.isPairingCodeExpired(issued, atMillis)

    private companion object {
        const val BEARER_PREFIX = "Bearer "
    }
}
