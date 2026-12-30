package id.warung.monitor.drive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import id.warung.monitor.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.SecureRandom
import java.util.Base64
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.ResponseTypeValues

/** Random, URL-safe OAuth `state` value (256 bits, no padding). */
internal fun newAuthorizationState(random: SecureRandom = SecureRandom()): String {
    val bytes = ByteArray(32).also(random::nextBytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/**
 * True only when the authorization response echoes the `state` this session
 * sent. A missing expected state means no flow is in progress, so the response
 * is refused instead of being exchanged with a stale PKCE verifier.
 */
internal fun authorizationStateMatches(expected: String?, actual: String?): Boolean =
    !expected.isNullOrBlank() && expected == actual

/** Token seam used by the Drive REST client and its tests. */
interface DriveAccessTokenProvider {
    /** Returns a valid access token, refreshing it when needed. */
    suspend fun accessToken(forceRefresh: Boolean = false): String?
}

data class GoogleDriveConnection(
    val configured: Boolean,
    val connected: Boolean,
    val email: String?,
    val needsReauth: Boolean,
)

sealed interface GoogleDriveConnectResult {
    data class Connected(val email: String?) : GoogleDriveConnectResult

    data object Cancelled : GoogleDriveConnectResult

    data class Failed(
        val message: String,
        val needsReauth: Boolean = false,
    ) : GoogleDriveConnectResult
}

/**
 * AppAuth Authorization Code + PKCE flow for Google Drive.
 *
 * Only the refresh token reaches disk, encrypted by [DriveTokenStore]; the
 * access token lives in memory. Authorization happens in Custom Tabs through
 * AppAuth's `RedirectUriReceiverActivity`, with no Google Play Services.
 */
class GoogleDriveAuthManager(
    private val context: Context,
    private val client: HttpClient,
    private val tokens: DriveTokenStore,
    private val settings: DriveSettingsStore,
    private val clientId: String = BuildConfig.GOOGLE_OAUTH_CLIENT_ID,
    private val redirectScheme: String = BuildConfig.GOOGLE_OAUTH_REDIRECT_SCHEME,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : DriveAccessTokenProvider, GoogleDriveAuth {

    private val authService = AuthorizationService(context)
    private val tokenMutex = Mutex()
    private var accessToken: String? = null
    private var accessTokenExpiresAt: Long = 0L
    private var pendingVerifier: String? = null
    private var pendingRedirectUri: Uri? = null
    private var pendingState: String? = null

    fun isConfigured(): Boolean = clientId.isNotBlank() && redirectScheme.isNotBlank()

    override suspend fun connectionState(): GoogleDriveConnection {
        val prefs = settings.read()
        val refresh = tokens.readRefreshToken()
        val reauth = prefs.needsReauth
        return GoogleDriveConnection(
            configured = isConfigured(),
            connected = isConfigured() && !refresh.isNullOrBlank() && !reauth,
            email = prefs.email,
            needsReauth = reauth,
        )
    }

    /** Builds the Custom Tabs intent and remembers the PKCE verifier in memory. */
    override fun authorizationIntent(): Intent? {
        if (!isConfigured()) return null
        val redirectUri = redirectUri()
        val verifier = CodeVerifierUtil.generateRandomCodeVerifier()
        val state = newAuthorizationState()
        val request = AuthorizationRequest.Builder(
            AuthorizationServiceConfiguration(
                AUTH_ENDPOINT.toUri(),
                TOKEN_ENDPOINT.toUri(),
            ),
            clientId,
            ResponseTypeValues.CODE,
            redirectUri,
        )
            .setScopes(SCOPE_DRIVE_FILE, SCOPE_EMAIL)
            .setAdditionalParameters(
                mapOf(
                    "access_type" to "offline",
                ),
            )
            .setPrompt(AuthorizationRequest.Prompt.CONSENT)
            .setCodeVerifier(verifier)
            .setState(state)
            .build()
        pendingVerifier = verifier
        pendingRedirectUri = redirectUri
        pendingState = state
        return try {
            authService.getAuthorizationRequestIntent(request)
        } catch (_: RuntimeException) {
            pendingVerifier = null
            pendingRedirectUri = null
            pendingState = null
            null
        }
    }

    override suspend fun completeAuthorization(
        resultCode: Int,
        data: Intent?,
    ): GoogleDriveConnectResult {
        val verifier = pendingVerifier
        val redirectUri = pendingRedirectUri ?: redirectUri()
        val expectedState = pendingState
        pendingVerifier = null
        pendingRedirectUri = null
        pendingState = null
        if (resultCode != Activity.RESULT_OK || data == null) {
            return GoogleDriveConnectResult.Cancelled
        }
        val exception = AuthorizationException.fromIntent(data)
        if (exception != null) {
            return GoogleDriveConnectResult.Failed(authorizationErrorMessage(exception))
        }
        val response = AuthorizationResponse.fromIntent(data)
            ?: return GoogleDriveConnectResult.Failed("Login Google gagal")
        // CSRF guard: an authorization response from another request (or a
        // crafted intent) must not be exchanged with this session's verifier.
        if (!authorizationStateMatches(expectedState, response.state)) {
            return GoogleDriveConnectResult.Failed("Login Google tidak cocok, coba lagi")
        }
        val code = response.authorizationCode?.takeIf { it.isNotBlank() }
            ?: return GoogleDriveConnectResult.Failed("Login Google gagal")
        if (verifier.isNullOrBlank()) {
            return GoogleDriveConnectResult.Failed("Sesi login kedaluwarsa, coba lagi")
        }
        return try {
            exchangeCode(code = code, codeVerifier = verifier, redirectUri = redirectUri)
        } catch (error: CancellationException) {
            throw error
        } catch (_: GoogleDriveTransientException) {
            GoogleDriveConnectResult.Failed("Tidak dapat menghubungi Google, coba lagi")
        } catch (_: Throwable) {
            GoogleDriveConnectResult.Failed("Login Google gagal")
        }
    }

    /** Exchanges one authorization code for tokens; internal for host tests. */
    internal suspend fun exchangeCode(
        code: String,
        codeVerifier: String,
        redirectUri: Uri = redirectUri(),
    ): GoogleDriveConnectResult {
        val params = Parameters.build {
            append("grant_type", "authorization_code")
            append("code", code)
            append("client_id", clientId)
            append("redirect_uri", redirectUri.toString())
            append("code_verifier", codeVerifier)
        }
        val (status, body) = postForm(params)
        val error = body?.string("error")
        val access = body?.string("access_token")
        if (status !in 200..299 || access.isNullOrBlank()) {
            if (error == "invalid_grant") {
                markNeedsReauth()
                return GoogleDriveConnectResult.Failed(
                    "Izin akun Google kedaluwarsa, hubungkan ulang",
                    needsReauth = true,
                )
            }
            return GoogleDriveConnectResult.Failed(
                if (status >= 500 || status == 429) {
                    "Google sedang bermasalah, coba lagi"
                } else {
                    "Login Google gagal"
                },
            )
        }
        val refresh = body.string("refresh_token")
        val storedRefresh = refresh ?: tokens.readRefreshToken()
        if (storedRefresh.isNullOrBlank()) {
            return GoogleDriveConnectResult.Failed(
                "Google tidak mengirim izin offline; coba hubungkan ulang",
            )
        }
        if (refresh != null) tokens.writeRefreshToken(refresh)
        storeAccessToken(access, body.expiresInSeconds())
        settings.setNeedsReauth(false)
        val email = fetchEmail(access) ?: settings.read().email
        if (email != null) settings.setEmail(email)
        return GoogleDriveConnectResult.Connected(email)
    }

    override suspend fun accessToken(forceRefresh: Boolean): String? {
        if (!isConfigured()) return null
        if (!forceRefresh) {
            accessToken?.takeIf { nowMillis() < accessTokenExpiresAt }?.let { return it }
        }
        return tokenMutex.withLock {
            if (!forceRefresh) {
                accessToken?.takeIf { nowMillis() < accessTokenExpiresAt }?.let { return@withLock it }
            }
            val refresh = tokens.readRefreshToken()
            if (refresh.isNullOrBlank()) {
                if (settings.read().needsReauth) throw GoogleDriveReauthRequiredException()
                return@withLock null
            }
            refreshAccessToken(refresh)
        }
    }

    /** Refreshes one access token; internal for host tests. */
    internal suspend fun refreshAccessToken(refreshToken: String): String {
        val params = Parameters.build {
            append("grant_type", "refresh_token")
            append("refresh_token", refreshToken)
            append("client_id", clientId)
        }
        val (status, body) = postForm(params)
        val error = body?.string("error")
        val access = body?.string("access_token")
        if (status !in 200..299 || access.isNullOrBlank()) {
            if (error == "invalid_grant") {
                markNeedsReauth()
                throw GoogleDriveReauthRequiredException()
            }
            if (status >= 500 || status == 429) {
                throw GoogleDriveTransientException("Google sedang bermasalah, coba lagi")
            }
            throw GoogleDrivePermanentException("Gagal memperbarui akses Google")
        }
        body.string("refresh_token")?.let { tokens.writeRefreshToken(it) }
        storeAccessToken(access, body.expiresInSeconds())
        settings.setNeedsReauth(false)
        return access
    }

    override suspend fun disconnect() {
        tokenMutex.withLock {
            accessToken = null
            accessTokenExpiresAt = 0L
            pendingVerifier = null
            pendingRedirectUri = null
            tokens.writeRefreshToken(null)
            settings.clearAccount()
        }
    }

    private suspend fun postForm(params: Parameters): Pair<Int, JsonObject?> {
        val response = try {
            client.post(TOKEN_ENDPOINT) {
                contentType(ContentType.Application.FormUrlEncoded)
                setBody(params.formUrlEncode())
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw GoogleDriveTransientException("Tidak dapat menghubungi Google", error)
        }
        val body = runCatching {
            Json.parseToJsonElement(response.bodyAsText()).jsonObject
        }.getOrNull()
        return response.status.value to body
    }

    private suspend fun fetchEmail(accessToken: String): String? = try {
        val response = client.get(USERINFO_ENDPOINT) {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
        }
        if (response.status.value in 200..299) {
            val body = runCatching {
                Json.parseToJsonElement(response.bodyAsText()).jsonObject
            }.getOrNull()
            body?.string("email")?.takeIf { it.contains("@") }
        } else {
            null
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }

    private suspend fun markNeedsReauth() {
        accessToken = null
        accessTokenExpiresAt = 0L
        tokens.writeRefreshToken(null)
        settings.setNeedsReauth(true)
    }

    private fun storeAccessToken(token: String, expiresInSeconds: Long) {
        accessToken = token
        val lifetime = expiresInSeconds.coerceAtLeast(0L) * 1000L
        accessTokenExpiresAt = nowMillis() + (lifetime - EXPIRY_MARGIN_MILLIS).coerceAtLeast(0L)
    }

    private fun redirectUri(): Uri = "$redirectScheme:$REDIRECT_PATH".toUri()

    private fun authorizationErrorMessage(exception: AuthorizationException): String = when (exception.code) {
        AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.code -> "Login dibatalkan"
        AuthorizationException.AuthorizationRequestErrors.ACCESS_DENIED.code -> "Akses Google ditolak"
        AuthorizationException.AuthorizationRequestErrors.INVALID_SCOPE.code ->
            "Izin Google Drive tidak lengkap"
        AuthorizationException.GeneralErrors.NETWORK_ERROR.code ->
            "Tidak dapat menghubungi Google, coba lagi"
        else -> "Login Google gagal"
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.expiresInSeconds(): Long =
        string("expires_in")?.toLongOrNull() ?: DEFAULT_EXPIRY_SECONDS

    companion object {
        const val AUTH_ENDPOINT: String = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT: String = "https://oauth2.googleapis.com/token"
        const val USERINFO_ENDPOINT: String = "https://www.googleapis.com/oauth2/v2/userinfo"
        const val SCOPE_DRIVE_FILE: String = "https://www.googleapis.com/auth/drive.file"
        const val SCOPE_EMAIL: String = "email"
        const val REDIRECT_PATH: String = "/oauth2redirect"
        const val DEFAULT_EXPIRY_SECONDS: Long = 3600L
        const val EXPIRY_MARGIN_MILLIS: Long = 60_000L
    }
}
