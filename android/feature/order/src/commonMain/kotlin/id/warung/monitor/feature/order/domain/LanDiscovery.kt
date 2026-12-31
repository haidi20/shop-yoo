package id.warung.monitor.feature.order.domain

/**
 * Pure naming and address rules of the LAN discovery step.
 *
 * The Android `NsdManager` and `ConnectivityManager` calls live behind
 * interfaces in `androidMain`; everything decided here (what a peer is called,
 * which TXT keys are published, which IPv4 the receiver prefers) is plain
 * Kotlin so it can be tested on the host.
 */
object LanDiscovery {

    /** TXT keys; both are public protocol facts, never warung data. */
    const val TXT_VERSION: String = "v"
    const val TXT_PROTOCOL: String = "proto"
    const val PROTOCOL_IMPORT: String = "import"

    /** One peer found by NSD or typed by hand. */
    data class Peer(
        val name: String,
        val host: String,
        val port: Int,
        val manual: Boolean = false,
    )

    /** One network interface address considered for the receiver bind. */
    data class AddressCandidate(
        val address: String,
        val interfaceName: String,
        val isLoopback: Boolean = false,
        val isLinkLocal: Boolean = false,
    )

    /**
     * Instance name shown in the sender's list.
     *
     * `<toko> - <model> <id>` with the random per-session [sessionId] last, so
     * two phones of the same model in one shop are distinguishable and the
     * stable device id never leaves the device. An empty store name falls back
     * to "Warung" instead of producing a leading separator.
     */
    fun instanceName(storeName: String, model: String, sessionId: String): String {
        val store = storeName.trim().ifEmpty { "Warung" }.take(MAX_NAME_PART)
        val device = model.trim().ifEmpty { "Android" }.take(MAX_NAME_PART)
        val session = sessionId.trim().filter { it.isLetterOrDigit() }.take(SESSION_ID_LENGTH)
        return if (session.isEmpty()) "$store - $device" else "$store - $device $session"
    }

    /** The only TXT record v1 publishes: protocol version and purpose. */
    fun txtRecord(): Map<String, String> = mapOf(
        TXT_VERSION to LanTransferProtocol.VERSION.toString(),
        TXT_PROTOCOL to PROTOCOL_IMPORT,
    )

    /**
     * Bonjour TXT record bytes: `len` + `key=value` per entry.
     *
     * `NsdManager` takes a map directly, iOS `NSNetService` takes raw bytes, so
     * the encoding lives here and is tested on the host. Entries that cannot be
     * encoded (empty key, or one entry over 255 bytes) are dropped rather than
     * truncated into something the other side cannot read.
     */
    fun encodeTxt(txt: Map<String, String>): ByteArray {
        val out = ArrayList<Byte>()
        for ((key, value) in txt) {
            if (key.isEmpty()) continue
            val entry = "$key=$value".encodeToByteArray()
            if (entry.size > MAX_TXT_ENTRY) continue
            out.add(entry.size.toByte())
            entry.forEach { out.add(it) }
        }
        return out.toByteArray()
    }

    /** Inverse of [encodeTxt]; malformed trailing bytes are ignored. */
    fun decodeTxt(bytes: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var index = 0
        while (index < bytes.size) {
            val length = bytes[index].toInt() and 0xFF
            index += 1
            if (length == 0) continue
            if (index + length > bytes.size) break
            val entry = bytes.copyOfRange(index, index + length).decodeToString()
            index += length
            val separator = entry.indexOf('=')
            if (separator <= 0) continue
            result[entry.substring(0, separator)] = entry.substring(separator + 1)
        }
        return result
    }

    /** True when the advertised TXT record describes a v1 importer. */
    fun acceptsTxt(txt: Map<String, String>): Boolean =
        txt[TXT_VERSION] == LanTransferProtocol.VERSION.toString() &&
            txt[TXT_PROTOCOL] == PROTOCOL_IMPORT

    /**
     * Best IPv4 to show as the manual fallback, or null when offline.
     *
     * Loopback and link-local (169.254/16) addresses are never reachable from
     * the other phone. Interface order is left to the caller, which passes the
     * active Wi-Fi first.
     */
    fun pickIpv4(candidates: List<AddressCandidate>): String? = candidates
        .firstOrNull { !it.isLoopback && !it.isLinkLocal && isIpv4(it.address) }
        ?.address

    /** True when [text] is a dotted-quad IPv4 literal with four 0..255 parts. */
    fun isIpv4(text: String): Boolean {
        val parts = text.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() &&
                part.length <= 3 &&
                part.all { it in '0'..'9' } &&
                part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    /** Splits a typed address into host and port, or null when unusable. */
    fun manualPeer(text: String): Peer? {
        val endpoint = LanTransferProtocol.parseManualAddress(text) ?: return null
        return Peer(
            name = "${endpoint.host}:${endpoint.port}",
            host = endpoint.host,
            port = endpoint.port,
            manual = true,
        )
    }

    private const val MAX_NAME_PART = 24
    private const val MAX_TXT_ENTRY = 255
    private const val SESSION_ID_LENGTH = 4
}
