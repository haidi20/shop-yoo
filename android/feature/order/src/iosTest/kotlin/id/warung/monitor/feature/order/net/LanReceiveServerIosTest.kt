package id.warung.monitor.feature.order.net

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.monitorDatabasePath
import id.warung.monitor.core.database.open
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
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * The receiver over a real loopback socket on the iOS simulator.
 *
 * Android proves the receiver with Robolectric; Kotlin/Native has none, so this
 * test is the iOS counterpart: it binds the real Ktor CIO server, pairs with
 * the code on screen, posts a body, and checks the bytes reached the cache
 * and the preview came back. Rust is stubbed because the checksum and conflict
 * rules are covered by `report-engine` tests on the host.
 */
class LanReceiveServerIosTest {

    private var clock = 1_000_000L
    private var codeCounter = 0
    private var tokenCounter = 0

    private class StubEngine : TransferEngine {
        var openedPath: String? = null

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
            openedPath = path
            return object : ImportSession {
                override fun preview(
                    dbPath: String,
                    policy: TransferConflictPolicy,
                ): TransferPreview = TransferPreview(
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

                override fun nextBatch(maxRows: Int): TransferBatch? = null
                override fun acknowledge(rows: Int) = Unit
                override fun summary(): TransferSummary = TransferSummary()
                override fun close() = Unit
            }
        }

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    @Test
    fun hello_pair_upload_and_preview_work_over_a_real_socket() = runBlocking {
        val cacheDir = NSTemporaryDirectory() + "lan-ios-" + NSUUID().UUIDString()
        val database = MonitorDatabase.open(monitorDatabasePath())
        val engine = StubEngine()
        val server = LanReceiveServer(
            repository = ReportTransferRepository(
                engine = engine,
                writer = TransferWriter(database),
            ),
            dbPath = monitorDatabasePath(),
            pairing = LanPairingState(
                now = { clock },
                newCode = { "12345${++codeCounter}" },
                newToken = { "token-${++tokenCounter}" },
            ),
            hello = {
                LanWire.Hello(name = "Warung iOS", model = "iPhone", appVersion = "0.2.71")
            },
            cacheDir = cacheDir,
            host = "127.0.0.1",
        )
        val client = HttpClient(CIO) { expectSuccess = false }
        val port = server.start()
        try {
            assertTrue(port > 0, "bound port was $port")

            val hello = client.get("http://127.0.0.1:$port${LanTransferProtocol.PATH_HELLO}")
            assertEquals(HttpStatusCode.OK, hello.status)
            assertEquals("Warung iOS", LanWire.readStringField(hello.bodyAsText(), "name"))

            val code = (server.state.value as LanReceiveState.Waiting).code
            val pair = client.post("http://127.0.0.1:$port${LanTransferProtocol.PATH_PAIR}") {
                contentType(ContentType.Application.Json)
                setBody("""{"code":"$code"}""")
            }
            assertEquals(HttpStatusCode.OK, pair.status)
            val token = assertNotNull(LanWire.readStringField(pair.bodyAsText(), "token"))

            val payload = "{\"type\":\"meta\",\"format\":\"shop-yoo-data\"}\n"
            val upload = client.post("http://127.0.0.1:$port${LanTransferProtocol.PATH_IMPORT}") {
                header(LanTransferProtocol.HEADER_AUTHORIZATION, "Bearer $token")
                header(LanTransferProtocol.HEADER_POLICY, LanTransferProtocol.DEFAULT_POLICY_HEADER)
                header(LanTransferProtocol.HEADER_SOURCE, "kirim")
                header(io.ktor.http.HttpHeaders.ContentLength, payload.length.toString())
                contentType(ContentType.parse(LanTransferProtocol.MEDIA_TYPE))
                setBody(payload)
            }
            val body = upload.bodyAsText()
            assertEquals(HttpStatusCode.OK, upload.status, body)
            assertEquals("2", body.substringAfter("\"insert\":").substringBefore(","))
            assertEquals(TransferConflictPolicy.UpdateIfNewer, server.pendingUpload()?.policy)

            val pending = assertNotNull(server.pendingUpload())
            assertEquals(payload.length.toLong(), cacheSize(pending.file.path.toString()))
            assertNotNull(engine.openedPath)
            assertTrue(server.state.value is LanReceiveState.Ready)
        } finally {
            server.shutdown()
            client.close()
            database.close()
        }
    }

    @Test
    fun a_wrong_code_reaches_the_third_attempt_and_closes_the_listener() = runBlocking {
        val cacheDir = NSTemporaryDirectory() + "lan-ios-" + NSUUID().UUIDString()
        val database = MonitorDatabase.open(monitorDatabasePath())
        val server = LanReceiveServer(
            repository = ReportTransferRepository(engine = StubEngine(), writer = TransferWriter(database)),
            dbPath = monitorDatabasePath(),
            pairing = LanPairingState(
                now = { clock },
                newCode = { "999999" },
                newToken = { "token" },
            ),
            hello = { LanWire.Hello(name = "Warung iOS", model = "iPhone", appVersion = "0.2.71") },
            cacheDir = cacheDir,
            host = "127.0.0.1",
        )
        val client = HttpClient(CIO) { expectSuccess = false }
        val port = server.start()
        try {
            repeat(2) {
                val wrong = client.post("http://127.0.0.1:$port${LanTransferProtocol.PATH_PAIR}") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"code":"000000"}""")
                }
                assertEquals(HttpStatusCode.Unauthorized, wrong.status)
            }
            val third = client.post("http://127.0.0.1:$port${LanTransferProtocol.PATH_PAIR}") {
                contentType(ContentType.Application.Json)
                setBody("""{"code":"000000"}""")
            }
            assertEquals(HttpStatusCode.Forbidden, third.status)
            assertEquals(
                LanWire.ERROR_LISTENER_CLOSED,
                LanWire.readStringField(third.bodyAsText(), "error"),
            )
            assertTrue(server.state.value is LanReceiveState.Closed)
        } finally {
            server.shutdown()
            client.close()
            database.close()
        }
    }

    private fun cacheSize(path: String): Long =
        kotlinx.io.files.SystemFileSystem.metadataOrNull(kotlinx.io.files.Path(path))?.size ?: 0L
}
