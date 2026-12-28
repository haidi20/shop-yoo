package id.warung.monitor.drive

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Drive REST is where status codes and multipart payloads become sync
 * decisions. A wrong mapping either loses a file or retries a revoked token
 * forever, so every branch is pinned here.
 */
class DriveRestClientTest {

    private class FakeTokenProvider(
        private var current: String? = "tok-1",
        private var refreshed: String? = null,
    ) : DriveAccessTokenProvider {
        val calls = mutableListOf<Boolean>()

        override suspend fun accessToken(forceRefresh: Boolean): String? {
            calls += forceRefresh
            if (forceRefresh && refreshed != null) current = refreshed
            return current
        }
    }

    private fun client(
        tokens: DriveAccessTokenProvider = FakeTokenProvider(),
        captured: MutableList<HttpRequestData>? = null,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): DriveRestClient {
        val engine = MockEngine { request ->
            captured?.add(request)
            handler(request)
        }
        return DriveRestClient(HttpClient(engine), tokens)
    }

    private fun MockRequestHandleScope.json(status: HttpStatusCode, body: String) = respond(
        content = body,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
    )

    private fun fileJson(
        id: String,
        name: String,
        mimeType: String = "application/jsonl",
        parentId: String = "root",
        appProperties: String = "",
    ): String = buildString {
        append("""{"id":"$id","name":"$name","mimeType":"$mimeType","parents":["$parentId"]""")
        if (appProperties.isNotEmpty()) append(""","appProperties":$appProperties""")
        append("""}""")
    }

    private suspend fun HttpRequestData.bodyText(): String = when (val content = body) {
        is OutgoingContent.ByteArrayContent -> String(content.bytes(), Charsets.UTF_8)
        else -> error("unexpected request body ${content::class}")
    }

    @Test
    fun ensureFolderReusesAnExistingFolder() = runTest {
        val captured = mutableListOf<HttpRequestData>()
        val client = client(captured = captured) {
            json(
                HttpStatusCode.OK,
                """{"files":[${fileJson("folder-1", "Sync", DriveRestClient.FOLDER_MIME)}]}""",
            )
        }

        val folder = client.ensureFolder("root", "Sync")

        assertEquals("folder-1", folder.id)
        assertTrue(folder.isFolder)
        assertEquals("root", folder.parentId)
        assertEquals(1, captured.size)
        assertTrue(captured.single().url.parameters["q"].orEmpty().contains("name = 'Sync'"))
    }

    @Test
    fun ensureFolderCreatesTheFolderWhenMissing() = runTest {
        val captured = mutableListOf<HttpRequestData>()
        var createdBody = ""
        val client = client(captured = captured) { request ->
            when (request.method) {
                HttpMethod.Get -> json(HttpStatusCode.OK, """{"files":[]}""")
                HttpMethod.Post -> {
                    createdBody = request.bodyText()
                    json(
                        HttpStatusCode.OK,
                        fileJson("folder-new", "Sync", DriveRestClient.FOLDER_MIME),
                    )
                }
                else -> error("unexpected ${request.method}")
            }
        }

        val folder = client.ensureFolder("root", "Sync")

        assertEquals("folder-new", folder.id)
        assertTrue(folder.isFolder)
        assertTrue(createdBody.contains("\"name\":\"Sync\""))
        assertTrue(createdBody.contains("\"parents\":[\"root\"]"))
        assertTrue(createdBody.contains("\"kind\":\"folder\""))
    }

    @Test
    fun listFilesPaginatesAndSkipsFolders() = runTest {
        val captured = mutableListOf<HttpRequestData>()
        val client = client(captured = captured) { request ->
            if (request.url.parameters["pageToken"] == "page-2") {
                json(
                    HttpStatusCode.OK,
                    """{"files":[${fileJson("file-2", "2.jsonl", parentId = "folder-1")}]}""",
                )
            } else {
                json(
                    HttpStatusCode.OK,
                    """{"files":[${fileJson("file-1", "1.jsonl", parentId = "folder-1")},""" +
                        fileJson("folder-1", "Sync", DriveRestClient.FOLDER_MIME, "folder-1") +
                        """],"nextPageToken":"page-2"}""",
                )
            }
        }

        val files = client.listFiles("folder-1")

        assertEquals(listOf("file-1", "file-2"), files.map { it.id })
        assertEquals(2, captured.size)
        assertEquals("page-2", captured[1].url.parameters["pageToken"])
        assertEquals("folder-1", files.first().parentId)
    }

    @Test
    fun uploadSendsMultipartMetadataAndPayload() = runTest {
        val captured = mutableListOf<HttpRequestData>()
        var uploadBody = ""
        val client = client(captured = captured) { request ->
            uploadBody = request.bodyText()
            json(
                HttpStatusCode.OK,
                fileJson(
                    "file-9",
                    "sync-1.jsonl",
                    appProperties = """{"kind":"sync","seq":"1"}""",
                ),
            )
        }

        val uploaded = client.uploadFile(
            parentId = "folder-1",
            name = "sync-1.jsonl",
            bytes = "baris-1\n".toByteArray(),
            mimeType = "application/x-ndjson",
            appProperties = mapOf("kind" to "sync", "seq" to "1"),
        )

        assertEquals("file-9", uploaded.id)
        assertEquals(mapOf("kind" to "sync", "seq" to "1"), uploaded.appProperties)
        val request = captured.single()
        assertTrue(request.body.contentType.toString().startsWith("multipart/related; boundary="))
        assertTrue(uploadBody.contains("\"name\":\"sync-1.jsonl\""))
        assertTrue(uploadBody.contains("\"kind\":\"sync\""))
        assertTrue(uploadBody.contains("baris-1"))
        assertEquals("Bearer tok-1", request.headers[HttpHeaders.Authorization])
    }

    @Test
    fun downloadReturnsRawBytes() = runTest {
        val captured = mutableListOf<HttpRequestData>()
        val client = client(captured = captured) {
            respond(
                content = "{\"rows\":[1]}".toByteArray(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }

        val bytes = client.downloadFile("file-9")

        assertEquals("{\"rows\":[1]}", String(bytes))
        assertTrue(captured.single().url.toString().contains("/files/file-9"))
        assertEquals("media", captured.single().url.parameters["alt"])
    }

    @Test
    fun deletingAMissingFileIsTreatedAsAlreadyGone() = runTest {
        val client = client {
            respond(content = "", status = HttpStatusCode.NotFound)
        }

        client.deleteFile("missing")
    }

    @Test
    fun a401RefreshesTheTokenAndRetriesOnce() = runTest {
        val tokens = FakeTokenProvider(current = "old", refreshed = "new")
        val captured = mutableListOf<HttpRequestData>()
        var calls = 0
        val client = client(tokens = tokens, captured = captured) {
            calls += 1
            if (calls == 1) {
                respond(content = "", status = HttpStatusCode.Unauthorized)
            } else {
                json(HttpStatusCode.OK, """{"files":[${fileJson("file-1", "1.jsonl")}]}""")
            }
        }

        val files = client.listFiles("folder-1")

        assertEquals(listOf("file-1"), files.map { it.id })
        assertEquals(listOf(false, true), tokens.calls)
        assertEquals(
            listOf("Bearer old", "Bearer new"),
            captured.map { it.headers[HttpHeaders.Authorization] },
        )
    }

    @Test
    fun aMissingRefreshedTokenRequiresReauth() = runTest {
        val tokens = FakeTokenProvider(current = "old", refreshed = null)
        var calls = 0
        val client = client(tokens = tokens) {
            calls += 1
            respond(content = "", status = HttpStatusCode.Unauthorized)
        }
        tokens.calls.clear()

        val error = runCatching { client.listFiles("folder-1") }.exceptionOrNull()

        assertTrue(error is GoogleDriveReauthRequiredException)
        // forceRefresh was requested, then the provider returned the same stale
        // token; a second 401 is not retried forever.
        assertEquals(2, calls)
    }

    @Test
    fun rateLimitAndServerFailuresAreTransient() = runTest {
        val rateLimited = client {
            json(
                HttpStatusCode.Forbidden,
                """{"error":{"errors":[{"reason":"rateLimitExceeded"}]}}""",
            )
        }
        val server = client { respond(content = "", status = HttpStatusCode.ServiceUnavailable) }
        val throttled = client { respond(content = "", status = HttpStatusCode.TooManyRequests) }

        assertTransient { rateLimited.listFiles("folder-1") }
        assertTransient { server.listFiles("folder-1") }
        assertTransient { throttled.listFiles("folder-1") }
    }

    @Test
    fun permissionAndMalformedRequestsArePermanentOrReauth() = runTest {
        val denied = client {
            json(
                HttpStatusCode.Forbidden,
                """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}""",
            )
        }
        val badRequest = client { respond(content = "", status = HttpStatusCode.BadRequest) }

        val deniedError = runCatching { denied.listFiles("folder-1") }.exceptionOrNull()
        assertTrue(deniedError is GoogleDriveReauthRequiredException)
        val badError = runCatching { badRequest.listFiles("folder-1") }.exceptionOrNull()
        assertTrue(badError is GoogleDrivePermanentException)
    }

    @Test
    fun invalidJsonBecomesAPermanentErrorInsteadOfCrashing() = runTest {
        val client = client { json(HttpStatusCode.OK, "not-json") }

        val error = runCatching { client.listFiles("folder-1") }.exceptionOrNull()

        assertTrue(error is GoogleDrivePermanentException)
    }

    private suspend fun assertTransient(block: suspend () -> Unit) {
        try {
            block()
            fail("expected GoogleDriveTransientException")
        } catch (error: GoogleDriveTransientException) {
            assertFalse(error.message.isNullOrBlank())
        }
    }
}
