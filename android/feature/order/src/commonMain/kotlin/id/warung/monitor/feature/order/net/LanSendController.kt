package id.warung.monitor.feature.order.net

import id.warung.monitor.feature.order.data.LanExportCache
import id.warung.monitor.feature.order.data.LanExportFile
import id.warung.monitor.feature.order.data.LanExportWriter
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanPeerDiscovery
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import id.warung.monitor.feature.order.domain.LanWire
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferCancelled
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.forLanSend
import id.warung.monitor.feature.order.domain.toUserMessage
import id.warung.monitor.feature.order.domain.withCodeInput
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * Sender half of the LAN transfer: find a receiver, pair, export, upload.
 *
 * Every failure becomes a [LanSendState.Failed] with Indonesian text; the
 * technical message of a Rust or Ktor error never reaches the screen. The
 * exported file is deleted as soon as the upload ends (success or not), so a
 * backup of the whole warung never lingers in the cache.
 *
 * The class is common code: Android and iOS differ only in how a peer is
 * discovered ([LanPeerDiscovery]), how the export reaches Rust
 * ([LanExportWriter]), and which Ktor engine runs ([lanSendHttpClient]).
 */
class LanSendController(
    private val repository: ReportTransferRepository,
    private val cacheDir: Path,
    private val exportRequest: () -> TransferExportRequest?,
    /**
     * Stable per-install id, stamped on every exported row.
     *
     * Without it the conflict rule has nothing to break ties on: two rows with
     * the same millisecond would resolve arbitrarily, so the same edit could
     * win on one phone and lose on the other.
     */
    private val deviceId: suspend () -> String,
    exportWriter: LanExportWriter,
    private val client: HttpClient = lanSendHttpClient(),
) {

    private val mutableState = MutableStateFlow<LanSendState>(LanSendState.Idle())
    val state: StateFlow<LanSendState> = mutableState.asStateFlow()

    private val exportCache = LanExportCache(cacheDir, exportWriter)
    private var cancelHandle: TransferCancelHandle? = null
    private var prepared: LanExportFile? = null

    /** Scans the LAN and publishes each peer as it resolves. */
    suspend fun discover(discovery: LanPeerDiscovery) {
        val current = mutableState.value
        mutableState.value = LanSendState.Idle(searching = true)
        val peers = try {
            discovery.discover { peer ->
                val state = mutableState.value
                if (state is LanSendState.Idle) {
                    mutableState.value = state.copy(peers = state.peers + peer)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Discovery can fail below the API layer (dead system service,
            // multicast refused). Treat it as "not found" so the manual
            // address stays usable instead of crashing the composition.
            emptyList()
        }
        mutableState.value = if (peers.isEmpty()) {
            LanSendState.Idle(
                searching = false,
                error = "Tidak ada HP penerima. Pastikan satu Wi-Fi, lalu isi alamat manual.",
            )
        } else {
            LanSendState.Idle(peers = peers, searching = false)
        }
        if (current is LanSendState.Idle && current.peers.isNotEmpty() && peers.isEmpty()) {
            mutableState.value = LanSendState.Idle(peers = current.peers, searching = false)
        }
    }

    /** Uses a typed `alamat:port` when mDNS is blocked. */
    fun useManualAddress(text: String) {
        val peer = LanDiscovery.manualPeer(text)
        mutableState.value = if (peer == null) {
            LanSendState.Idle(
                peers = (mutableState.value as? LanSendState.Idle)?.peers.orEmpty(),
                error = "Alamat tidak valid. Contoh: 192.168.43.1:8080",
            )
        } else {
            LanSendState.Paired(peer = peer)
        }
    }

    fun select(peer: LanDiscovery.Peer) {
        mutableState.value = LanSendState.Paired(peer = peer)
    }

    fun updateCode(text: String) {
        val state = mutableState.value as? LanSendState.Paired ?: return
        mutableState.value = state.withCodeInput(text)
    }

    /** Returns to the receiver list, keeping the peers already found. */
    fun backToPeers() {
        val peers = when (val state = mutableState.value) {
            is LanSendState.Paired -> emptyList()
            is LanSendState.Idle -> state.peers
            else -> emptyList()
        }
        mutableState.value = LanSendState.Idle(peers = peers)
    }

    fun cancel() {
        cancelHandle?.cancel()
        cancelHandle = null
    }

    /**
     * Pairs with [peer], exports the backup to the cache, then uploads it.
     *
     * The pairing code is sent once; a wrong code leaves the sender on the
     * code screen with the remaining attempts shown by the receiver's text.
     */
    suspend fun send(peer: LanDiscovery.Peer, code: String, onlyCurrentPeriod: Boolean) {
        val base = exportRequest()
        if (base == null) {
            mutableState.value = LanSendState.Failed(peer, "Mesin laporan tidak tersedia")
            return
        }
        val source = base.forLanSend(onlyCurrentPeriod, deviceId())
        val paired = LanSendState.Paired(peer = peer, typedCode = code)
        mutableState.value = paired.copy(connecting = true)
        val token = try {
            pair(peer, code)
        } catch (error: PairRefused) {
            mutableState.value = paired.copy(error = error.message)
            return
        } catch (error: Exception) {
            mutableState.value = LanSendState.Failed(peer, connectionMessage(error))
            return
        }
        val handle = repository.newCancelHandle()
        if (handle == null) {
            mutableState.value = LanSendState.Failed(peer, "Mesin laporan tidak tersedia")
            return
        }
        cancelHandle = handle
        mutableState.value = LanSendState.Exporting(peer)
        val export = try {
            exportCache.prepare(source, handle)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // "Batal" cancels the job; that is not an export failure and must
            // leave the coroutine cancelled instead of painting an error.
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = if (error is TransferCancelled) {
                paired.copy(connecting = false)
            } else {
                LanSendState.Failed(peer, error.toUserMessage("Gagal menyiapkan berkas kirim"))
            }
            return
        } finally {
            cancelHandle = null
        }
        prepared = export
        try {
            upload(peer, token, export)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A dropped Wi-Fi, a closed receiver, or a dead socket arrives
            // here as an exception; it must land on the screen, not escape
            // the composition scope and crash the app.
            mutableState.value = LanSendState.Failed(peer, connectionMessage(error))
        } finally {
            export.delete()
            prepared = null
        }
    }

    /** Removes any cached export when the screen leaves. */
    fun close() {
        cancelHandle?.cancel()
        cancelHandle = null
        prepared?.delete()
        prepared = null
        client.close()
    }

    private suspend fun pair(peer: LanDiscovery.Peer, code: String): String {
        val response = client.post("http://${peer.host}:${peer.port}${LanTransferProtocol.PATH_PAIR}") {
            contentType(ContentType.Application.Json)
            setBody("""{"code":${LanWire.writeJsonString(code)}}""")
            header(LanTransferProtocol.HEADER_SOURCE, SOURCE_LABEL)
        }
        if (response.status.value == 401 || response.status.value == 403 ||
            response.status.value == 410
        ) {
            val message = LanWire.readStringField(response.bodyAsText(), "message")
                ?: "Kode salah atau sudah kedaluwarsa"
            throw PairRefused(message)
        }
        if (!response.status.isSuccess()) {
            throw TransferFailure("HP penerima menolak koneksi (${response.status.value})")
        }
        return LanWire.readStringField(response.bodyAsText(), "token")
            ?: throw TransferFailure("HP penerima tidak mengirim sesi")
    }

    private suspend fun upload(peer: LanDiscovery.Peer, token: String, export: LanExportFile) {
        val total = SystemFileSystem.metadataOrNull(export.path)?.size ?: 0L
        mutableState.value = LanSendState.Uploading(
            peer = peer,
            fileName = export.name,
            sent = 0,
            total = total,
        )
        // The file is streamed from disk, never loaded into memory: a full
        // warung backup may be hundreds of megabytes. Progress comes from the
        // body writer itself instead of Ktor's upload plugin, so the same code
        // reports bytes on JVM and on Kotlin/Native.
        val body = PathUploadContent(
            path = export.path,
            byteCount = total,
            onProgress = { sent ->
                mutableState.value = LanSendState.Uploading(
                    peer = peer,
                    fileName = export.name,
                    sent = sent,
                    total = total,
                )
            },
        )
        val response = client.post(
            "http://${peer.host}:${peer.port}${LanTransferProtocol.PATH_IMPORT}",
        ) {
            header(LanTransferProtocol.HEADER_AUTHORIZATION, "Bearer $token")
            header(LanTransferProtocol.HEADER_POLICY, LanTransferProtocol.DEFAULT_POLICY_HEADER)
            header(LanTransferProtocol.HEADER_SOURCE, SOURCE_LABEL)
            setBody(body)
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val message = LanWire.readStringField(text, "message")
                ?: "HP penerima menolak berkas (${response.status.value})"
            mutableState.value = LanSendState.Failed(peer, message)
            return
        }
        val preview = PreviewFields.parse(text)
        mutableState.value = LanSendState.Done(
            peer = peer,
            bytes = export.result.bytes,
            lines = export.result.lines,
            insert = preview.insert,
            update = preview.update,
            skip = preview.skip,
            errorRows = preview.error,
        )
    }

    private fun connectionMessage(error: Exception): String =
        "Tidak bisa menghubungi HP penerima. Pastikan satu Wi-Fi dan AP isolation " +
            "di router tidak memblokir. (${error::class.simpleName})"

    /** Thrown when the receiver answered "wrong/expired code"; message is for the screen. */
    private class PairRefused(override val message: String) : Exception(message)

    private data class PreviewFields(
        val insert: Int,
        val update: Int,
        val skip: Int,
        val error: Int,
    ) {
        companion object {
            fun parse(json: String) = PreviewFields(
                insert = json.intAfter("\"insert\":"),
                update = json.intAfter("\"update\":"),
                skip = json.intAfter("\"skip\":"),
                error = json.intAfter("\"error\":"),
            )

            private fun String.intAfter(key: String): Int =
                substringAfter(key, "0").takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0
        }
    }

    private companion object {
        const val SOURCE_LABEL = "kirim"
    }
}

/** Timeouts shared by both engines; a full backlog can take minutes. */
internal object LanSendTimeouts {
    /** Upload of a whole warung backup, including slow shop Wi-Fi. */
    const val REQUEST_MILLIS: Long = 15 * 60 * 1000L

    /** Fail fast when the receiver is not on this network. */
    const val CONNECT_MILLIS: Long = 15_000L

    /** The receiver reads the body as it arrives; long pauses are stalls. */
    const val SOCKET_MILLIS: Long = 15 * 60 * 1000L
}

/**
 * Creates the sender's HTTP client for the current platform.
 *
 * Android uses OkHttp, iOS uses CIO. Both keep `expectSuccess = false` so a
 * refusal reaches the state machine instead of throwing before the body is
 * read, and both apply [LanSendTimeouts].
 */
internal expect fun lanSendHttpClient(): io.ktor.client.HttpClient
