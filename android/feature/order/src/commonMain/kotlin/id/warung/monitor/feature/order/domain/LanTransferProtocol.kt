package id.warung.monitor.feature.order.domain

/**
 * Wire contract for moving a warung backup between two phones on one LAN.
 *
 * The sender exports a JSONL v3 file with Rust, then posts it to the receiver
 * over plain HTTP on the same Wi-Fi; the receiver runs the server. Both sides
 * must agree on the paths, headers, and pairing rules below, so they live in
 * one shared object instead of being repeated in UI code. See
 * `docs/lan-transfer-plan.md` §6–§8.
 *
 * Nothing here parses or decides data: the format, checksum, and conflict
 * behavior stay in Rust `report-engine`. These values only describe the
 * envelope that carries the file.
 */
object LanTransferProtocol {

    /** Envelope version announced in `/v1/hello` and the NSD TXT record. */
    const val VERSION: Int = 1

    /** NSD/mDNS service type; the instance name is random per session. */
    const val SERVICE_TYPE: String = "_shopyoo._tcp"

    /** Body media type of `POST /v1/import`: raw JSONL v3, one object per line. */
    const val MEDIA_TYPE: String = "application/x-ndjson"

    /** Public receiver info: `{name, model, appVersion, protocol}`. */
    const val PATH_HELLO: String = "/v1/hello"

    /** Exchanges the 6-digit code for a single-use session token. */
    const val PATH_PAIR: String = "/v1/pair"

    /** Uploads one JSONL file; the only write endpoint. */
    const val PATH_IMPORT: String = "/v1/import"

    /** Returns the preview of the last upload that has not been imported yet. */
    const val PATH_IMPORT_PREVIEW: String = "/v1/import/preview"

    /** `Bearer <token>`; the token never touches disk or logs. */
    const val HEADER_AUTHORIZATION: String = "Authorization"

    /** `skip` | `newer` | `replace`; missing means [DEFAULT_POLICY_HEADER]. */
    const val HEADER_POLICY: String = "X-Shopyoo-Policy"

    /** Free-form sender label shown in the receiver log, e.g. `kirim`. */
    const val HEADER_SOURCE: String = "X-Shopyoo-Source"

    /** Machine-readable error code echoed beside the JSON body. */
    const val HEADER_ERROR: String = "X-Shopyoo-Error"

    /** The code shown on the receiver screen; exactly six ASCII digits. */
    const val CODE_LENGTH: Int = 6

    /** A code is valid for two minutes from the moment it is shown. */
    const val CODE_TTL_MILLIS: Long = 120_000L

    /** Three wrong codes close the listener; the receiver screen must reopen. */
    const val MAX_PAIR_ATTEMPTS: Int = 3

    /** Session token entropy; the token itself is opaque to this module. */
    const val TOKEN_BITS: Int = 256

    /** Wireless policy header values, matching the Rust conflict policy. */
    const val POLICY_SKIP: String = "skip"
    const val POLICY_NEWER: String = "newer"
    const val POLICY_REPLACE: String = "replace"

    /** Used when a sender omits [HEADER_POLICY]; ReplaceAll must be explicit. */
    const val DEFAULT_POLICY_HEADER: String = POLICY_NEWER

    /**
     * One receiver address the sender can type when NSD is blocked.
     *
     * [port] is always explicit: the receiver binds a random port, so there is
     * no default that could silently point at another app.
     */
    data class LanEndpoint(val host: String, val port: Int)

    /**
     * Parses the manual fallback `alamat:port`, or null when it is unusable.
     *
     * Accepts `192.168.43.1:8080`, `receiver.local:8080`, and the same values
     * with an `http://` prefix (pasted from a browser). Anything else - a
     * missing port, a port outside 1..65535, or a host with a path, space,
     * or empty label - is rejected so the UI can ask again instead of
     * building a URL that fails later with a confusing message.
     */
    fun parseManualAddress(text: String): LanEndpoint? {
        val trimmed = text.trim().removePrefix("http://").removeSuffix("/")
        val separator = trimmed.lastIndexOf(':')
        if (separator <= 0 || separator == trimmed.lastIndex) return null
        val host = trimmed.substring(0, separator)
        val port = trimmed.substring(separator + 1)
        if (host.isEmpty() || !host.all(::isHostChar)) return null
        if (port.length > 5 || !port.all { it in '0'..'9' }) return null
        val value = port.toIntOrNull() ?: return null
        if (value !in 1..65_535) return null
        return LanEndpoint(host = host, port = value)
    }

    private fun isHostChar(char: Char): Boolean =
        char in '0'..'9' ||
            char in 'a'..'z' ||
            char in 'A'..'Z' ||
            char == '.' ||
            char == '-' ||
            char == '_'

    /**
     * True for exactly [CODE_LENGTH] ASCII digits.
     *
     * `Char.isDigit()` is deliberately not used: it accepts other Unicode
     * digit scripts, which the receiver never generates or compares.
     */
    fun isValidPairingCode(code: String): Boolean =
        code.length == CODE_LENGTH && code.all { it in '0'..'9' }

    /**
     * True once a code issued at [issuedAtMillis] can no longer be used.
     *
     * A clock that jumps backward yields a negative age, which is treated as
     * "not expired": the code still has to be typed and is still single-use,
     * so a wrong clock must not lock a cashier out immediately.
     */
    fun isPairingCodeExpired(issuedAtMillis: Long, nowMillis: Long): Boolean =
        nowMillis - issuedAtMillis >= CODE_TTL_MILLIS

    /** True when another wrong code must close the listener. */
    fun isPairAttemptsExhausted(failedAttempts: Int): Boolean =
        failedAttempts >= MAX_PAIR_ATTEMPTS

    /** Header value for [policy]. */
    fun conflictPolicyHeader(policy: TransferConflictPolicy): String = when (policy) {
        TransferConflictPolicy.SkipExisting -> POLICY_SKIP
        TransferConflictPolicy.UpdateIfNewer -> POLICY_NEWER
        TransferConflictPolicy.ReplaceAll -> POLICY_REPLACE
    }

    /**
     * Policy named by a request header.
     *
     * A missing or unknown value falls back to [DEFAULT_POLICY_HEADER]
     * (`UpdateIfNewer`), never to ReplaceAll: a destructive policy is only
     * used when the sender spells it correctly and the receiver confirms it.
     */
    fun conflictPolicyFromHeader(value: String?): TransferConflictPolicy =
        when (value?.trim()?.lowercase()) {
            POLICY_SKIP -> TransferConflictPolicy.SkipExisting
            POLICY_REPLACE -> TransferConflictPolicy.ReplaceAll
            else -> TransferConflictPolicy.UpdateIfNewer
        }
}
