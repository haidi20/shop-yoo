package id.warung.monitor.feature.order.net

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.data.LanReceiveCacheFile
import id.warung.monitor.feature.order.data.MAX_IMPORT_BYTES
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import id.warung.monitor.feature.order.domain.LanWire
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LanReceiveServerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var database: MonitorDatabase
    private var clock = 1_000_000L
    private var codeCounter = 0
    private var tokenCounter = 0

    private val engine = StubEngine()
    private val client = HttpClient(OkHttp) { expectSuccess = false }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
        client.close()
    }

    /** The receiver only opens, previews, and writes; the rest is unused. */
    private class StubEngine : TransferEngine {
        var openedPath: String? = null
        var previewPolicy: TransferConflictPolicy? = null
        var rejectOpen: TransferFailure? = null

        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw AssertionError("not used")

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult = throw AssertionError("not used")

        override fun openImport(path: String): ImportSession {
            rejectOpen?.let { throw it }
            openedPath = path
            return object : ImportSession {
                override fun preview(
                    dbPath: String,
                    policy: TransferConflictPolicy,
                ): TransferPreview {
                    previewPolicy = policy
                    return TransferPreview(
                        counts = TransferCounts(insert = 2, update = 1),
                        orders = 3,
                        items = 4,
                        catalog = 1,
                        paymentMethods = 1,
                        hasStore = true,
                        errors = emptyList(),
                        errorsTruncated = false,
                        version = 3,
                        dbSchema = 19,
                        appVersion = "0.2.71",
                        exportedAt = "2026-12-30T10:00:00Z",
                    )
                }

                override fun nextBatch(maxRows: Int): TransferBatch? = null

                override fun acknowledge(rows: Int) = Unit

                override fun summary(): TransferSummary = TransferSummary()

                override fun close() = Unit
            }
        }

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    private fun pairing() = LanPairingState(
        now = { clock },
        newCode = { "12345${codeCounter++ % 10}" },
        newToken = { "token-${tokenCounter++}" },
    )

    private fun server(): LanReceiveServer = LanReceiveServer(
        repository = ReportTransferRepository(engine = engine, writer = TransferWriter(database)),
        dbPath = "/data/monitor.db",
        pairing = pairing(),
        hello = { LanWire.Hello(name = "Warung A", model = "SM-A176B", appVersion = "0.2.71") },
        cacheDir = temp.root.absolutePath,
        host = "127.0.0.1",
    )

    private fun readCacheFile(file: LanReceiveCacheFile): String =
        java.io.File(file.path.toString()).readText()

    private fun cacheFileExists(file: LanReceiveCacheFile): Boolean =
        java.io.File(file.path.toString()).exists()

    private fun currentCode(server: LanReceiveServer): String =
        (server.state.value as LanReceiveState.Waiting).code

    @Test
    fun hello_is_public_and_carries_no_warung_data() = runTest {
        val server = server()
        val port = server.start()
        try {
            val response = client.get("http://127.0.0.1:$port${LanTransferProtocol.PATH_HELLO}")
            val body = response.bodyAsText()

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("Warung A", LanWire.readStringField(body, "name"))
            assertEquals("1", body.substringAfter("\"protocol\":").substringBefore("}"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun a_wrong_code_counts_down_and_the_third_closes_the_listener() = runTest {
        val server = server()
        val port = server.start()
        try {
            repeat(2) {
                val response = postPair(port, "000000")
                assertEquals(HttpStatusCode.Unauthorized, response.status)
                assertEquals("wrong_code", LanWire.readStringField(response.bodyAsText(), "error"))
            }

            val third = postPair(port, "000000")

            assertEquals(HttpStatusCode.Forbidden, third.status)
            assertEquals("listener_closed", LanWire.readStringField(third.bodyAsText(), "error"))
            assertTrue(server.state.value is LanReceiveState.Closed)
        } finally {
            server.stop()
        }
    }

    @Test
    fun an_expired_code_is_refused_with_gone() = runTest {
        val server = server()
        val port = server.start()
        try {
            val code = currentCode(server)
            clock += LanTransferProtocol.CODE_TTL_MILLIS

            val response = postPair(port, code)

            assertEquals(HttpStatusCode.Gone, response.status)
            assertEquals("code_expired", LanWire.readStringField(response.bodyAsText(), "error"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun the_upload_reaches_rust_and_the_preview_is_served_once() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))

            val upload = upload(port, token, payload = VALID_PAYLOAD)

            assertEquals(HttpStatusCode.OK, upload.status)
            assertEquals(
                "2",
                upload.bodyAsText().substringAfter("\"insert\":").substringBefore(","),
            )
            assertEquals(TransferConflictPolicy.UpdateIfNewer, engine.previewPolicy)
            val pending = assertNotNull(server.pendingUpload())
            assertEquals(VALID_PAYLOAD, readCacheFile(pending.file))
            assertEquals(VALID_PAYLOAD.length.toLong(), File(engine.openedPath!!).length())
            assertTrue(server.state.value is LanReceiveState.Ready)

            val preview = client.get(
                "http://127.0.0.1:$port${LanTransferProtocol.PATH_IMPORT_PREVIEW}",
            ) {
                header(LanTransferProtocol.HEADER_AUTHORIZATION, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, preview.status)
        } finally {
            server.stop()
        }
    }

    @Test
    fun the_token_uploads_only_once() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)
            server.release(assertNotNull(server.pendingUpload()))

            val second = upload(port, token, VALID_PAYLOAD)

            assertEquals(HttpStatusCode.Unauthorized, second.status)
        } finally {
            server.stop()
        }
    }

    @Test
    fun a_second_upload_while_one_waits_is_rejected_as_busy() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)

            val second = upload(port, token, VALID_PAYLOAD)

            assertEquals(HttpStatusCode.Conflict, second.status)
            assertEquals("busy", LanWire.readStringField(second.bodyAsText(), "error"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun the_policy_header_maps_to_the_rust_policy() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))

            val upload = upload(
                port,
                token,
                VALID_PAYLOAD,
                policy = LanTransferProtocol.POLICY_REPLACE,
            )

            assertEquals(HttpStatusCode.OK, upload.status)
            assertEquals(TransferConflictPolicy.ReplaceAll, engine.previewPolicy)
        } finally {
            server.stop()
        }
    }

    @Test
    fun a_bad_file_is_rejected_and_nothing_is_kept() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            engine.rejectOpen = TransferFailure("File rusak atau tidak lengkap")

            val rejected = upload(port, token, "not jsonl\n")

            assertEquals(HttpStatusCode.UnprocessableEntity, rejected.status)
            assertEquals("bad_file", LanWire.readStringField(rejected.bodyAsText(), "error"))
            assertTrue(server.state.value is LanReceiveState.Failed)
            assertNull(server.pendingUpload())
            assertEquals(0, temp.root.listFiles().orEmpty().size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun a_footer_checksum_mismatch_from_rust_is_a_bad_file_and_keeps_nothing() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            // Rust report-engine rejects the payload in openImport; the
            // receiver must map it to bad_file and clean the cache.
            engine.rejectOpen = TransferFailure("transfer checksum does not match")

            val rejected = upload(port, token, VALID_PAYLOAD)

            assertEquals(HttpStatusCode.UnprocessableEntity, rejected.status)
            assertEquals("bad_file", LanWire.readStringField(rejected.bodyAsText(), "error"))
            assertNull(server.pendingUpload())
            assertEquals(0, temp.root.listFiles().orEmpty().size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun a_declared_body_above_the_2_gib_cap_is_rejected_before_it_is_written() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))

            // OkHttp always derives Content-Length from the body, so a lying
            // size is only possible on a raw socket - which is exactly the
            // hostile case the cap must stop before a byte is written.
            val status = rawRequest(
                port = port,
                headers = listOf(
                    "POST ${LanTransferProtocol.PATH_IMPORT} HTTP/1.1",
                    "Host: 127.0.0.1:$port",
                    "Authorization: Bearer $token",
                    "Content-Length: ${MAX_IMPORT_BYTES + 1}",
                    "Content-Type: ${LanTransferProtocol.MEDIA_TYPE}",
                ),
            )

            assertTrue(status.startsWith("HTTP/1.1 413"), "status was: $status")
            assertEquals(0, temp.root.listFiles().orEmpty().size)
        } finally {
            server.stop()
        }
    }

    /** Sends only the request line and headers, then reads the status line. */
    private suspend fun rawRequest(port: Int, headers: List<String>): String =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            java.net.Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val writer = socket.getOutputStream().writer(Charsets.UTF_8)
                writer.write(headers.joinToString("\r\n", postfix = "\r\n\r\n"))
                writer.flush()
                socket.getInputStream().bufferedReader(Charsets.UTF_8).readLine().orEmpty()
            }
        }

    @Test
    fun a_body_that_stops_short_of_its_content_length_is_rejected_and_deleted() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))

            // Declares 100 bytes but closes the socket after 10: the receiver
            // must treat the short body as a broken transfer, not a valid file.
            val status = rawRequestWithBody(
                port = port,
                headers = listOf(
                    "POST ${LanTransferProtocol.PATH_IMPORT} HTTP/1.1",
                    "Host: 127.0.0.1:$port",
                    "Authorization: Bearer $token",
                    "Content-Length: 100",
                    "Content-Type: ${LanTransferProtocol.MEDIA_TYPE}",
                ),
                body = "0123456789",
            )

            assertTrue(status.startsWith("HTTP/1.1 400"), "status was: $status")
            assertEquals(0, temp.root.listFiles().orEmpty().size)
            assertNull(server.pendingUpload())
        } finally {
            server.stop()
        }
    }

    @Test
    fun starting_twice_reuses_the_listener_and_issues_a_new_code() = runTest {
        val server = server()
        val firstPort = server.start()
        try {
            val firstCode = currentCode(server)

            val secondPort = server.start()

            assertEquals(firstPort, secondPort)
            assertNotEquals(firstCode, currentCode(server))
        } finally {
            server.stop()
        }
    }

    @Test
    fun sequential_repreviews_keep_the_newest_policy() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)

            server.repreview(TransferConflictPolicy.SkipExisting)
            server.repreview(TransferConflictPolicy.ReplaceAll)
            server.repreview(TransferConflictPolicy.UpdateIfNewer)

            assertEquals(TransferConflictPolicy.UpdateIfNewer, server.pendingUpload()?.policy)
            assertEquals(
                TransferConflictPolicy.UpdateIfNewer,
                (server.state.value as LanReceiveState.Ready).policy,
            )
            assertEquals(1, temp.root.listFiles().orEmpty().size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun overlapping_repreviews_never_leave_state_and_pending_disagreeing() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)

            // One Rust session cannot run two previews at once; the gate in
            // repreview() must serialize them and the screen must show the
            // same policy the pending upload will import with.
            val jobs = listOf(
                launch { server.repreview(TransferConflictPolicy.SkipExisting) },
                launch { server.repreview(TransferConflictPolicy.ReplaceAll) },
                launch { server.repreview(TransferConflictPolicy.UpdateIfNewer) },
            )
            jobs.forEach { it.join() }

            val pendingPolicy = assertNotNull(server.pendingUpload()).policy
            val ready = server.state.value as LanReceiveState.Ready
            assertEquals(pendingPolicy, ready.policy)
            assertEquals(1, temp.root.listFiles().orEmpty().size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun an_explicit_new_code_drops_the_waiting_file_so_the_next_sender_is_not_busy(
    ) = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)
            val pending = assertNotNull(server.pendingUpload())

            server.newCode(dropPending = true)

            assertNull(server.pendingUpload())
            assertTrue(!cacheFileExists(pending.file))
            assertTrue(server.state.value is LanReceiveState.Waiting)

            // A fresh pairing may upload again: no leftover 409 busy.
            val nextToken = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, nextToken, VALID_PAYLOAD).status)
        } finally {
            server.stop()
        }
    }

    @Test
    fun re_entering_the_tab_keeps_the_waiting_file() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)
            val pending = assertNotNull(server.pendingUpload())

            // start() re-issues a code on re-entry; that must not throw away
            // a file the cashier has not imported yet.
            server.start()

            assertEquals(pending, server.pendingUpload())
            assertTrue(cacheFileExists(pending.file))
        } finally {
            server.stop()
        }
    }

    @Test
    fun a_failed_write_keeps_the_preview_and_the_file_for_a_retry() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)
            val pending = assertNotNull(server.pendingUpload())

            server.markImportFailed("Gagal menyimpan data")

            val ready = server.state.value as LanReceiveState.Ready
            assertEquals("Gagal menyimpan data", ready.importError)
            assertEquals(pending.preview.counts, ready.preview.counts)
            assertEquals(pending, server.pendingUpload())
            assertTrue(cacheFileExists(pending.file))
        } finally {
            server.stop()
        }
    }

    @Test
    fun pause_closes_the_socket_and_a_later_start_binds_a_new_port() = runTest {
        val server = server()
        val firstPort = server.start()
        try {
            server.pause()

            assertTrue(server.port == 0)
            assertEquals(LanReceiveState.Closed, server.state.value)
            assertEquals(0, temp.root.listFiles().orEmpty().size)

            val secondPort = server.start()

            assertTrue(secondPort != 0)
            assertEquals(secondPort, server.port)
            assertTrue(server.state.value is LanReceiveState.Waiting)
        } finally {
            server.stop()
        }
    }

    @Test
    fun shutdown_refuses_to_bind_again() = runTest {
        val server = server()
        assertTrue(server.start() != 0)

        server.shutdown()

        // The terminal teardown is final: a composition that outlives its
        // screen cannot reopen a socket, and the old port is forgotten.
        assertEquals(0, server.start())
        assertEquals(0, server.port)
        assertEquals(LanReceiveState.Closed, server.state.value)
    }

    @Test
    fun repreview_replaces_the_policy_without_touching_the_pending_file() = runTest {
        val server = server()
        val port = server.start()
        try {
            val token = pairForToken(port, currentCode(server))
            assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)
            val pending = assertNotNull(server.pendingUpload())
            assertTrue(cacheFileExists(pending.file))

            val preview = server.repreview(TransferConflictPolicy.ReplaceAll)

            assertNotNull(preview)
            assertEquals(TransferConflictPolicy.ReplaceAll, engine.previewPolicy)
            assertEquals(TransferConflictPolicy.ReplaceAll, server.pendingUpload()?.policy)
            val ready = server.state.value as LanReceiveState.Ready
            assertEquals(TransferConflictPolicy.ReplaceAll, ready.policy)
            assertTrue(cacheFileExists(pending.file))
        } finally {
            server.stop()
        }
    }

    /** Sends headers plus a short body, then reads the status line. */
    private suspend fun rawRequestWithBody(
        port: Int,
        headers: List<String>,
        body: String,
    ): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        java.net.Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            out.write(headers.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
            out.write(body.toByteArray())
            out.flush()
            socket.shutdownOutput()
            socket.getInputStream().bufferedReader(Charsets.UTF_8).readLine().orEmpty()
        }
    }

    @Test
    fun import_without_a_token_is_rejected() = runTest {
        val server = server()
        val port = server.start()
        try {
            val response = upload(port, "nope", VALID_PAYLOAD)

            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals("unauthorized", LanWire.readStringField(response.bodyAsText(), "error"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun leaving_the_screen_releases_the_pending_file_and_closes_the_server() = runTest {
        val server = server()
        val port = server.start()
        val token = pairForToken(port, currentCode(server))
        assertEquals(HttpStatusCode.OK, upload(port, token, VALID_PAYLOAD).status)
        val pending = assertNotNull(server.pendingUpload())

        server.stop()

        assertNull(server.pendingUpload())
        assertTrue(!cacheFileExists(pending.file))
        assertEquals(LanReceiveState.Closed, server.state.value)
    }

    private suspend fun postPair(port: Int, code: String): HttpResponse =
        client.post("http://127.0.0.1:$port${LanTransferProtocol.PATH_PAIR}") {
            contentType(ContentType.Application.Json)
            setBody("""{"code":"$code"}""")
        }

    private suspend fun pairForToken(port: Int, code: String): String {
        val response = postPair(port, code)
        assertEquals(HttpStatusCode.OK, response.status)
        return assertNotNull(LanWire.readStringField(response.bodyAsText(), "token"))
    }

    private suspend fun upload(
        port: Int,
        token: String,
        payload: String,
        policy: String = LanTransferProtocol.POLICY_NEWER,
    ): HttpResponse = client.post(
        "http://127.0.0.1:$port${LanTransferProtocol.PATH_IMPORT}",
    ) {
        header(LanTransferProtocol.HEADER_AUTHORIZATION, "Bearer $token")
        header(LanTransferProtocol.HEADER_POLICY, policy)
        header(LanTransferProtocol.HEADER_SOURCE, "kirim")
        contentType(ContentType.parse(LanTransferProtocol.MEDIA_TYPE))
        setBody(payload)
        header("Content-Length", payload.toByteArray().size.toString())
    }

    private companion object {
        /** Not a real backup: the stub engine accepts it; Rust is tested elsewhere. */
        const val VALID_PAYLOAD = "{\"type\":\"meta\",\"format\":\"shop-yoo-data\"}\n"
    }
}
