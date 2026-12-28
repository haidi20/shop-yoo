package id.warung.monitor.drive

import id.warung.monitor.feature.order.sync.DriveClient
import id.warung.monitor.feature.order.sync.DriveFile
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import java.io.ByteArrayOutputStream
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Google Drive v3 REST implementation of [DriveClient].
 *
 * Uses the narrow `drive.file` scope: only files and folders created by this
 * app are visible. Every request carries the bearer token from
 * [DriveAccessTokenProvider]; a 401 triggers one forced token refresh and
 * retry. No token, URL, or response body is logged.
 */
class DriveRestClient(
    private val client: HttpClient,
    private val tokens: DriveAccessTokenProvider,
) : DriveClient {

    override suspend fun ensureFolder(parentId: String, name: String): DriveFile {
        val query = "mimeType = '$FOLDER_MIME' and trashed = false and " +
            "name = '${escape(name)}' and '${escape(parentId)}' in parents"
        val existing = listAll(parentId, query).firstOrNull { it.isFolder && it.name == name }
        if (existing != null) return existing
        val metadata = buildJsonObject {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            putJsonArray("parents") { add(JsonPrimitive(parentId)) }
            putJsonObject("appProperties") { put("kind", JsonPrimitive("folder")) }
        }
        val response = authorizedRequest { token ->
            client.post(FILES_URL) {
                bearer(token)
                parameter("fields", FILE_FIELDS)
                contentType(ContentType.Application.Json)
                setBody(metadata.toString())
            }
        }
        val body = requireSuccess(response)
        return parseFile(parseObject(body.bodyAsText()), parentId)
            ?: throw GoogleDrivePermanentException("Google Drive tidak mengembalikan folder")
    }

    override suspend fun listFolders(parentId: String): List<DriveFile> {
        val query = "mimeType = '$FOLDER_MIME' and trashed = false and " +
            "'${escape(parentId)}' in parents"
        return listAll(parentId, query).filter { it.isFolder }
    }

    override suspend fun listFiles(parentId: String): List<DriveFile> {
        val query = "'${escape(parentId)}' in parents and trashed = false"
        return listAll(parentId, query).filterNot { it.isFolder }
    }

    override suspend fun uploadFile(
        parentId: String,
        name: String,
        bytes: ByteArray,
        mimeType: String,
        appProperties: Map<String, String>,
    ): DriveFile {
        val boundary = "shop-yoo-" + UUID.randomUUID().toString().replace("-", "")
        val metadata = buildJsonObject {
            put("name", name)
            put("mimeType", mimeType)
            putJsonArray("parents") { add(JsonPrimitive(parentId)) }
            if (appProperties.isNotEmpty()) {
                putJsonObject("appProperties") {
                    appProperties.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
                }
            }
        }
        val head = "--$boundary\r\n" +
            "Content-Type: application/json; charset=UTF-8\r\n\r\n" +
            "${metadata}\r\n" +
            "--$boundary\r\n" +
            "Content-Type: $mimeType\r\n\r\n"
        val tail = "\r\n--$boundary--\r\n"
        val body = ByteArrayOutputStream().apply {
            write(head.toByteArray(Charsets.UTF_8))
            write(bytes)
            write(tail.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        val response = authorizedRequest { token ->
            client.post(UPLOAD_URL) {
                bearer(token)
                parameter("uploadType", "multipart")
                parameter("fields", FILE_FIELDS)
                contentType(ContentType.parse("multipart/related; boundary=$boundary"))
                header(HttpHeaders.ContentLength, body.size.toString())
                setBody(body)
            }
        }
        val responseBody = requireSuccess(response)
        return parseFile(parseObject(responseBody.bodyAsText()), parentId)
            ?: throw GoogleDrivePermanentException("Google Drive tidak mengembalikan file")
    }

    override suspend fun downloadFile(fileId: String): ByteArray {
        val response = authorizedRequest { token ->
            client.get("$FILES_URL/${fileId.encodeURLPathPart()}") {
                bearer(token)
                parameter("alt", "media")
            }
        }
        return requireSuccess(response).bodyAsBytes()
    }

    override suspend fun deleteFile(fileId: String) {
        val response = authorizedRequest { token ->
            client.delete("$FILES_URL/${fileId.encodeURLPathPart()}") {
                bearer(token)
            }
        }
        requireSuccess(response, allowNotFound = true)
    }

    private suspend fun listAll(parentId: String, query: String): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val response = authorizedRequest { token ->
                client.get(FILES_URL) {
                    bearer(token)
                    parameter("fields", LIST_FIELDS)
                    parameter("pageSize", PAGE_SIZE)
                    parameter("q", query)
                    pageToken?.let { parameter("pageToken", it) }
                }
            }
            val body = parseObject(requireSuccess(response).bodyAsText())
            body["files"]?.jsonArray?.forEach { element ->
                parseFile(element.jsonObject, parentId)?.let(files::add)
            }
            pageToken = body["nextPageToken"]?.jsonPrimitive?.contentOrNull
        } while (!pageToken.isNullOrBlank())
        return files
    }

    private suspend fun authorizedRequest(block: suspend (String) -> HttpResponse): HttpResponse {
        val firstToken = tokens.accessToken(forceRefresh = false)
            ?: throw GoogleDriveReauthRequiredException()
        val first = execute(block, firstToken)
        if (first.status.value != 401) return first
        val refreshed = tokens.accessToken(forceRefresh = true)
            ?: throw GoogleDriveReauthRequiredException()
        return execute(block, refreshed)
    }

    private suspend fun execute(block: suspend (String) -> HttpResponse, token: String): HttpResponse =
        try {
            block(token)
        } catch (error: CancellationException) {
            throw error
        } catch (error: GoogleDriveReauthRequiredException) {
            throw error
        } catch (error: GoogleDriveTransientException) {
            throw error
        } catch (error: GoogleDrivePermanentException) {
            throw error
        } catch (error: Throwable) {
            throw GoogleDriveTransientException("Tidak dapat menghubungi Google", error)
        }

    private suspend fun requireSuccess(
        response: HttpResponse,
        allowNotFound: Boolean = false,
    ): HttpResponse {
        val code = response.status.value
        if (code in 200..299) return response
        if (allowNotFound && code == 404) return response
        val reason = errorReason(response)
        when {
            code == 401 -> throw GoogleDriveReauthRequiredException()
            code == 403 && reason in AUTH_REASONS ->
                throw GoogleDriveReauthRequiredException()
            code == 403 && reason in RETRY_REASONS ->
                throw GoogleDriveTransientException("Google Drive sedang sibuk, coba lagi")
            code == 403 -> throw GoogleDrivePermanentException("Akses Google Drive ditolak")
            code == 429 || code >= 500 ->
                throw GoogleDriveTransientException("Google Drive sedang tidak tersedia")
            else -> throw GoogleDrivePermanentException("Permintaan Google Drive gagal")
        }
    }

    private suspend fun errorReason(response: HttpResponse): String? = runCatching {
        val body = parseObject(response.bodyAsText())
        val nested = body["error"]?.jsonObject
        nested?.get("errors")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("reason")?.jsonPrimitive?.contentOrNull
            ?: nested?.get("status")?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private fun parseFile(obj: JsonObject, fallbackParent: String): DriveFile? {
        val id = obj.string("id") ?: return null
        val name = obj.string("name") ?: return null
        val mime = obj.string("mimeType").orEmpty()
        val parents = obj["parents"]?.jsonArray?.mapNotNull {
            it.jsonPrimitive.contentOrNull
        }
        val appProperties = obj["appProperties"]?.jsonObject?.mapValues { (_, value) ->
            value.jsonPrimitive.contentOrNull.orEmpty()
        }.orEmpty()
        val created = parseTime(obj.string("createdTime"))
        val modified = parseTime(obj.string("modifiedTime")).takeIf { it > 0L } ?: created
        val size = obj.string("size")?.toLongOrNull() ?: 0L
        return DriveFile(
            id = id,
            name = name,
            parentId = parents?.firstOrNull() ?: fallbackParent,
            isFolder = mime == FOLDER_MIME,
            createdAt = created,
            modifiedAt = modified,
            size = size,
            appProperties = appProperties,
        )
    }

    private fun parseObject(text: String): JsonObject =
        runCatching { Json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw GoogleDrivePermanentException("Respons Google Drive tidak valid") }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun io.ktor.client.request.HttpRequestBuilder.bearer(token: String) {
        header(HttpHeaders.Authorization, "Bearer $token")
    }

    private fun parseTime(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        return runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    companion object {
        const val FILES_URL: String = "https://www.googleapis.com/drive/v3/files"
        const val UPLOAD_URL: String = "https://www.googleapis.com/upload/drive/v3/files"
        const val FOLDER_MIME: String = "application/vnd.google-apps.folder"
        const val PAGE_SIZE: Int = 1000
        const val FILE_FIELDS: String =
            "id,name,parents,mimeType,createdTime,modifiedTime,size,appProperties,trashed"
        const val LIST_FIELDS: String = "nextPageToken, files($FILE_FIELDS)"

        private val AUTH_REASONS = setOf(
            "insufficientPermissions",
            "authError",
            "invalidCredentials",
            "unauthorized",
        )
        private val RETRY_REASONS = setOf(
            "rateLimitExceeded",
            "userRateLimitExceeded",
            "backendError",
        )
    }
}
