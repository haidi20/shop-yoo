package id.warung.monitor.feature.order.net

import id.warung.monitor.feature.order.data.MAX_IMPORT_BYTES
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import id.warung.monitor.feature.order.domain.LanWire
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferPreview
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.withLock

/** What the "Terima" screen shows while the listener runs. */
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

/**
 * HTTP receiver of the LAN transfer, alive only while the "Terima" screen is
 * open.
 *
 * The server owns no business rule. The body is capped at 2 GiB while it is
 * copied, Rust `report-engine` verifies the footer checksum and computes the
 * preview, and Room writes the approved batches. What lives here is the
 * envelope: pairing, the single-use token, and one pending upload.
 */
class LanReceiveServer(
    private val repository: ReportTransferRepository,
    private val dbPath: String,
    private val pairing: LanPairingState,
    private val hello: () -> LanWire.Hello,
    private val cacheDir: File,
    private val host: String = "0.0.0.0",
) {

    /** A verified upload waiting for the cashier's "Impor". */
    data class PendingUpload(
        val preview: TransferPreview,
        val policy: TransferConflictPolicy,
        val source: String,
        val file: File,
        val session: ImportSession,
    )

    private val mutableState = MutableStateFlow<LanReceiveState>(LanReceiveState.Closed)
    private val lock = Any()
    private val lifecycle = Any()

    /**
     * Bumped by every [pause]/[shutdown]. [start] captures it before binding
     * and publishes only when it is unchanged, so a listener that finished
     * binding after the screen left is stopped instead of leaked.
     */
    private var generation = 0
    private var disposed = false

    /**
     * Serializes Kotlin-side previews. Rust already guards the session with a
     * mutex; this gate keeps the publish order matching the tap order, so a
     * slower earlier preview cannot overwrite a newer policy on the screen.
     */
    private val previewGate = Mutex()

    /** Only the most recent re-preview may publish its result. */
    private var repreviewSeq = 0L
    private var server: EmbeddedServer<*, *>? = null
    private var pending: PendingUpload? = null

    val state: StateFlow<LanReceiveState> = mutableState.asStateFlow()

    /** The port actually bound; 0 until [start] finishes. */
    var port: Int = 0
        private set

    /**
     * Binds a random port, shows a fresh code, and answers requests.
     *
     * Idempotent: asking again while the listener is alive keeps the bound
     * port and only issues a new code, instead of starting a second server
     * whose predecessor would be orphaned. The stable port is what lets a
     * sender that typed the old `alamat:port` retry after "Kode baru".
     *
     * Returns 0 when the listener was paused or the screen disposed while
     * the bind was in flight; that listener is stopped, never published.
     */
    suspend fun start(): Int {
        val generationAtStart = synchronized(lifecycle) {
            if (disposed) return 0
            if (server != null) {
                newCode()
                return port
            }
            generation
        }
        // Bind outside the critical section: `resolvedConnectors()` suspends.
        val created = embeddedServer(CIO, host = host, port = 0) { installRoutes() }
        created.start(wait = false)
        val bound = created.engine.resolvedConnectors().first().port
        val adopted = synchronized(lifecycle) {
            if (generation == generationAtStart && server == null && !disposed) {
                server = created
                port = bound
                true
            } else {
                false
            }
        }
        if (!adopted) {
            created.engine.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
            return 0
        }
        newCode()
        return port
    }

    /**
     * Stops answering and forgets the token/file but keeps the server
     * reusable, so re-entering the Terima tab binds again.
     *
     * Non-suspending on purpose: the screen calls it synchronously from a tab
     * switch, so it cannot interleave with a later [start] coroutine and leave
     * a visible code with no listener behind it.
     */
    fun pause() {
        synchronized(lifecycle) {
            generation += 1
            server?.engine?.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
            server = null
            port = 0
        }
        pairing.close()
        synchronized(lock) {
            pending?.let(::releaseLocked)
            pending = null
        }
        mutableState.value = LanReceiveState.Closed
    }

    /** Suspending alias of [pause] for callers already inside a coroutine. */
    suspend fun stop() = pause()

    /**
     * Terminal teardown from a Compose `onDispose`: the composition scope is
     * already cancelled, so nothing may suspend. Later [start] calls refuse.
     */
    fun shutdown() {
        disposed = true
        pause()
    }

    /** The upload the cashier may import now; null when nothing is waiting. */
    fun pendingUpload(): PendingUpload? = synchronized(lock) { pending }

    /** Deletes the cache file and closes the Rust session after an import. */
    fun release(upload: PendingUpload) = synchronized(lock) {
        if (pending === upload) pending = null
        releaseLocked(upload)
    }

    /** Publishes the import tally; the token is spent and cannot upload again. */
    fun markDone(insert: Int, update: Int, skip: Int, error: Int) = synchronized(lock) {
        pairing.revoke()
        mutableState.value = LanReceiveState.Done(insert, update, skip, error)
    }

    fun markFailed(message: String) {
        mutableState.value = LanReceiveState.Failed(message)
    }

    /**
     * The import could not be written; the preview stays on screen with the
     * error so the cashier can retry instead of re-sending the file.
     */
    fun markImportFailed(message: String) = synchronized(lock) {
        val upload = pending ?: return@synchronized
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
     * shows the error, because a half-validated session must not be imported.
     */
    suspend fun repreview(policy: TransferConflictPolicy): TransferPreview? {
        val sequence = synchronized(lock) { ++repreviewSeq }
        // A quick second tap must not let the earlier, slower preview
        // overwrite the newer policy once it finishes.
        return previewGate.withLock {
            val upload = synchronized(lock) { pending } ?: return@withLock null
            if (sequence != synchronized(lock) { repreviewSeq }) return@withLock null
            val preview = try {
                repository.preview(upload.session, dbPath, policy)
            } catch (error: Exception) {
                release(upload)
                pairing.revoke()
                mutableState.value = LanReceiveState.Failed(
                    error.message ?: "Berkas tidak bisa dibaca",
                )
                return@withLock null
            }
            val upToDate = synchronized(lock) {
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

    /**
     * Issues a fresh code and resets the attempt counter.
     *
     * A new code starts a new session: a file still waiting for the previous
     * code is dropped, otherwise the next sender would be refused `409 busy`
     * with no way to clear it short of leaving the screen.
     */
    fun newCode(dropPending: Boolean = false) {
        synchronized(lock) {
            // Only an explicit "Kode baru"/"Terima lagi" ends the session.
            // start() re-issuing a code on re-entry must not silently throw
            // away a file that is still waiting to be imported.
            if (dropPending) {
                pending?.let(::releaseLocked)
                pending = null
                repreviewSeq += 1
            }
        }
        val snapshot = pairing.issueCode()
        mutableState.value = LanReceiveState.Waiting(snapshot.code, snapshot.expiresAtMillis)
    }

    private fun releaseLocked(upload: PendingUpload) {
        runCatching { upload.session.close() }
        upload.file.delete()
    }

    private fun Application.installRoutes() {
        routing {
            get(LanTransferProtocol.PATH_HELLO) {
                call.respondText(
                    text = LanWire.helloJson(hello()),
                    contentType = ContentType.Application.Json,
                )
            }

            post(LanTransferProtocol.PATH_PAIR) {
                val body = call.receiveChannel().readBodyString(PAIR_BODY_LIMIT)
                val code = body?.let { LanWire.readStringField(it, "code") }
                if (code == null) {
                    call.respondError(
                        HttpStatusCode.BadRequest,
                        LanWire.ERROR_WRONG_CODE,
                        "Kode tidak terbaca",
                    )
                    return@post
                }
                when (val result = pairing.pair(code)) {
                    is LanPairingState.PairResult.Paired -> call.respondText(
                        text = LanWire.pairResponseJson(
                            LanWire.PairResponse(result.token, result.expiresAtMillis),
                        ),
                        contentType = ContentType.Application.Json,
                    )
                    is LanPairingState.PairResult.Wrong -> call.respondError(
                        HttpStatusCode.Unauthorized,
                        LanWire.ERROR_WRONG_CODE,
                        "Kode salah, sisa ${result.attemptsLeft} percobaan",
                    )
                    LanPairingState.PairResult.Expired -> call.respondError(
                        HttpStatusCode.Gone,
                        LanWire.ERROR_CODE_EXPIRED,
                        "Kode sudah kedaluwarsa, ketik kode baru di HP penerima",
                    )
                    LanPairingState.PairResult.Closed -> {
                        mutableState.value = LanReceiveState.Closed
                        call.respondError(
                            HttpStatusCode.Forbidden,
                            LanWire.ERROR_LISTENER_CLOSED,
                            "Terlalu banyak percobaan, buka ulang layar Terima",
                        )
                    }
                }
            }

            post(LanTransferProtocol.PATH_IMPORT) {
                if (!authorized(call)) return@post
                if (synchronized(lock) { pending } != null) {
                    call.respondError(
                        HttpStatusCode.Conflict,
                        LanWire.ERROR_BUSY,
                        "Masih ada berkas yang menunggu impor",
                    )
                    return@post
                }
                val length = call.request.contentLength()
                if (length == null) {
                    call.respondError(
                        HttpStatusCode.LengthRequired,
                        LanWire.ERROR_BAD_FILE,
                        "Ukuran berkas tidak diketahui",
                    )
                    return@post
                }
                if (length > MAX_IMPORT_BYTES) {
                    call.respondError(
                        HttpStatusCode.PayloadTooLarge,
                        LanWire.ERROR_TOO_LARGE,
                        "Berkas lebih dari 2 GB",
                    )
                    return@post
                }
                if (!pairing.claimUpload()) {
                    call.respondError(
                        HttpStatusCode.Unauthorized,
                        LanWire.ERROR_UNAUTHORIZED,
                        "Sesi sudah dipakai, pasangkan ulang",
                    )
                    return@post
                }
                val policy = LanTransferProtocol.conflictPolicyFromHeader(
                    call.request.headers[LanTransferProtocol.HEADER_POLICY],
                )
                val source = call.request.headers[LanTransferProtocol.HEADER_SOURCE]
                    ?.take(SOURCE_MAX_LENGTH)
                    ?.filterNot { it.isISOControl() }
                    .orEmpty()
                mutableState.value = LanReceiveState.Uploading
                val file = File.createTempFile("lan-in-", ".jsonl", cacheDir)
                val received = copyBody(call, file)
                if (received == null) {
                    file.delete()
                    pairing.clearUpload()
                    showWaiting()
                    return@post
                }
                if (received != length) {
                    file.delete()
                    pairing.clearUpload()
                    mutableState.value =
                        LanReceiveState.Failed("Kiriman terputus, ulangi dari HP pengirim")
                    call.respondError(
                        HttpStatusCode.BadRequest,
                        LanWire.ERROR_BAD_FILE,
                        "Kiriman terputus, ulangi dari HP pengirim",
                    )
                    return@post
                }
                val failure = openPending(file, policy, source)
                if (failure != null) {
                    call.respondError(
                        HttpStatusCode.UnprocessableEntity,
                        failure.code,
                        failure.message,
                    )
                    return@post
                }
                val preview = synchronized(lock) { pending }?.preview
                    ?: return@post
                call.respondText(
                    text = LanWire.previewJson(LanWire.previewOf(preview)),
                    contentType = ContentType.Application.Json,
                )
            }

            get(LanTransferProtocol.PATH_IMPORT_PREVIEW) {
                if (!authorized(call)) return@get
                val upload = synchronized(lock) { pending }
                if (upload == null) {
                    call.respondError(
                        HttpStatusCode.NotFound,
                        LanWire.ERROR_BAD_FILE,
                        "Belum ada berkas yang diunggah",
                    )
                    return@get
                }
                call.respondText(
                    text = LanWire.previewJson(LanWire.previewOf(upload.preview)),
                    contentType = ContentType.Application.Json,
                )
            }
        }
    }

    /** Copies the body with the same 2 GiB cap the file-import path uses. */
    private suspend fun copyBody(call: ApplicationCall, file: File): Long? {
        var copied = 0L
        val buffer = ByteArray(COPY_BUFFER)
        try {
            val channel = call.receiveChannel()
            file.outputStream().use { output ->
                while (true) {
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read < 0) break
                    if (read == 0) {
                        // Nothing buffered yet: yield instead of spinning a
                        // core while a slow sender is still sending.
                        yield()
                        continue
                    }
                    copied += read
                    if (copied > MAX_IMPORT_BYTES) {
                        call.respondError(
                            HttpStatusCode.PayloadTooLarge,
                            LanWire.ERROR_TOO_LARGE,
                            "Berkas lebih dari 2 GB",
                        )
                        return null
                    }
                    output.write(buffer, 0, read)
                }
            }
            return copied
        } catch (error: Exception) {
            mutableState.value = LanReceiveState.Failed("Kiriman terputus, ulangi dari HP pengirim")
            return null
        }
    }

    /** Opens the file in Rust and previews it; null on success. */
    private suspend fun openPending(
        file: File,
        policy: TransferConflictPolicy,
        source: String,
    ): LanWire.ErrorResponse? {
        val session = try {
            repository.openImport(file.absolutePath)
                ?: throw TransferFailure("Mesin laporan tidak tersedia")
        } catch (error: Exception) {
            file.delete()
            pairing.clearUpload()
            val message = error.message ?: "Berkas tidak bisa dibaca"
            mutableState.value = LanReceiveState.Failed(message)
            return LanWire.ErrorResponse(LanWire.ERROR_BAD_FILE, message)
        }
        val preview = try {
            repository.preview(session, dbPath, policy)
        } catch (error: Exception) {
            runCatching { session.close() }
            file.delete()
            pairing.clearUpload()
            val message = error.message ?: "Berkas tidak bisa dibaca"
            mutableState.value = LanReceiveState.Failed(message)
            return LanWire.ErrorResponse(LanWire.ERROR_BAD_FILE, message)
        }
        synchronized(lock) {
            pending = PendingUpload(preview, policy, source, file, session)
        }
        mutableState.value = LanReceiveState.Ready(preview, policy, source)
        return null
    }

    private suspend fun authorized(call: ApplicationCall): Boolean {
        if (pairing.authorize(call.request.headers[LanTransferProtocol.HEADER_AUTHORIZATION])) {
            return true
        }
        call.respondError(
            HttpStatusCode.Unauthorized,
            LanWire.ERROR_UNAUTHORIZED,
            "Sesi tidak berlaku, pasangkan ulang",
        )
        return false
    }

    private fun showWaiting() {
        val snapshot = pairing.snapshot()
        mutableState.value = LanReceiveState.Waiting(snapshot.code, snapshot.expiresAtMillis)
    }

    private companion object {
        const val COPY_BUFFER = 64 * 1024
        const val PAIR_BODY_LIMIT = 512
        const val SOURCE_MAX_LENGTH = 64
    }
}

private suspend fun ApplicationCall.respondError(
    status: HttpStatusCode,
    code: String,
    message: String,
) {
    response.header(LanTransferProtocol.HEADER_ERROR, code)
    respondText(
        text = LanWire.errorJson(LanWire.ErrorResponse(code, message)),
        contentType = ContentType.Application.Json,
        status = status,
    )
}

/** Reads at most [limit] bytes as UTF-8; null when the body is longer. */
private suspend fun ByteReadChannel.readBodyString(limit: Int): String? {
    val buffer = ByteArray(256)
    val out = ByteArrayOutputStream()
    while (true) {
        val read = readAvailable(buffer, 0, buffer.size)
        if (read < 0) break
        if (read == 0) {
            yield()
            continue
        }
        if (out.size() + read > limit) return null
        out.write(buffer, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
}
