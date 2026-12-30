package id.warung.monitor.drive

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.feature.settings.domain.BackupFrequency
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.http.parseQueryString
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GoogleDriveAuthManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private class InMemoryTokenStore(var refresh: String? = null) : DriveTokenStore {
        override suspend fun readRefreshToken(): String? = refresh

        override suspend fun hasRefreshToken(): Boolean = refresh != null

        override suspend fun writeRefreshToken(token: String?) {
            refresh = token?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private class InMemorySettingsStore(
        var current: DriveSettings = DriveSettings(),
    ) : DriveSettingsStore {
        override suspend fun read(): DriveSettings = current

        override suspend fun setEmail(email: String?) {
            current = current.copy(email = email)
        }

        override suspend fun setNeedsReauth(value: Boolean) {
            current = current.copy(needsReauth = value)
        }

        override suspend fun setLastSyncAt(value: Long) {
            current = current.copy(lastSyncAt = value)
        }

        override suspend fun setLastBackupAt(value: Long) {
            current = current.copy(lastBackupAt = value)
        }

        override suspend fun setBackupFrequency(frequency: BackupFrequency) {
            current = current.copy(backupFrequency = frequency)
        }

        override suspend fun setBackupEnabled(enabled: Boolean) {
            current = current.copy(backupEnabled = enabled)
        }

        override suspend fun setWifiOnly(wifiOnly: Boolean) {
            current = current.copy(wifiOnly = wifiOnly)
        }

        override suspend fun setDeviceLabel(label: String) {
            current = current.copy(deviceLabel = label)
        }

        override suspend fun clearAccount() {
            current = current.copy(
                email = null,
                needsReauth = false,
                lastSyncAt = null,
                lastBackupAt = null,
            )
        }
    }

    private fun manager(
        tokens: DriveTokenStore = InMemoryTokenStore(),
        settings: DriveSettingsStore = InMemorySettingsStore(),
        clientId: String = CLIENT_ID,
        redirectScheme: String = REDIRECT_SCHEME,
        clock: () -> Long = { NOW },
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): GoogleDriveAuthManager = GoogleDriveAuthManager(
        context = context,
        client = HttpClient(MockEngine { request -> handler(request) }),
        tokens = tokens,
        settings = settings,
        clientId = clientId,
        redirectScheme = redirectScheme,
        nowMillis = clock,
    )

    private fun MockRequestHandleScope.json(status: HttpStatusCode, body: String) = respond(
        content = body,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
    )

    private suspend fun HttpRequestData.bodyText(): String = when (val content = body) {
        is OutgoingContent.ByteArrayContent -> String(content.bytes(), Charsets.UTF_8)
        else -> error("unexpected request body ${content::class}")
    }

    @Test
    fun connectionStateStartsDisconnected() = runTest {
        val auth = manager { error("no request expected") }

        val state = auth.connectionState()

        assertTrue(state.configured)
        assertFalse(state.connected)
        assertNull(state.email)
        assertFalse(state.needsReauth)
    }

    @Test
    fun anUnconfiguredClientCannotStartAuthorization() = runTest {
        val auth = manager(clientId = "") { error("no request expected") }

        assertFalse(auth.connectionState().configured)
        assertNull(auth.authorizationIntent())
        assertNull(auth.accessToken())
    }

    @Test
    fun exchangeCodeStoresRefreshTokenAndEmail() = runTest {
        val tokens = InMemoryTokenStore()
        val settings = InMemorySettingsStore()
        var tokenForm = ""
        val auth = manager(tokens = tokens, settings = settings) { request ->
            when (request.url.toString()) {
                GoogleDriveAuthManager.TOKEN_ENDPOINT -> {
                    tokenForm = request.bodyText()
                    json(
                        HttpStatusCode.OK,
                        """{"access_token":"acc-1","refresh_token":"ref-1","expires_in":3600,"token_type":"Bearer"}""",
                    )
                }
                GoogleDriveAuthManager.USERINFO_ENDPOINT -> {
                    assertEquals("Bearer acc-1", request.headers[HttpHeaders.Authorization])
                    json(HttpStatusCode.OK, """{"email":"warung@example.com"}""")
                }
                else -> error("unexpected url ${request.url}")
            }
        }

        val result = auth.exchangeCode(
            code = "code-1",
            codeVerifier = "verifier-1",
            redirectUri = Uri.parse("$REDIRECT_SCHEME:/oauth2redirect"),
        )

        assertEquals(GoogleDriveConnectResult.Connected("warung@example.com"), result)
        assertEquals("ref-1", tokens.refresh)
        assertEquals("warung@example.com", settings.current.email)
        assertFalse(settings.current.needsReauth)
        val form = parseQueryString(tokenForm)
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("code-1", form["code"])
        assertEquals("verifier-1", form["code_verifier"])
        assertEquals(CLIENT_ID, form["client_id"])
        assertEquals("$REDIRECT_SCHEME:/oauth2redirect", form["redirect_uri"])

        val state = auth.connectionState()
        assertTrue(state.connected)
        assertEquals("warung@example.com", state.email)
        assertEquals("acc-1", auth.accessToken())
    }

    @Test
    fun accessTokenIsCachedUntilForcedRefresh() = runTest {
        val tokens = InMemoryTokenStore(refresh = "ref-1")
        val settings = InMemorySettingsStore()
        var tokenRequests = 0
        var form = ""
        val auth = manager(tokens = tokens, settings = settings) { request ->
            tokenRequests += 1
            form = request.bodyText()
            json(
                HttpStatusCode.OK,
                """{"access_token":"acc-$tokenRequests","expires_in":3600}""",
            )
        }

        assertEquals("acc-1", auth.accessToken())
        assertEquals("acc-1", auth.accessToken())
        assertEquals(1, tokenRequests)

        assertEquals("acc-2", auth.accessToken(forceRefresh = true))
        assertEquals(2, tokenRequests)
        val parsed = parseQueryString(form)
        assertEquals("refresh_token", parsed["grant_type"])
        assertEquals("ref-1", parsed["refresh_token"])
        assertEquals(CLIENT_ID, parsed["client_id"])
    }

    @Test
    fun expiredAccessTokenRefreshesBeforeUse() = runTest {
        var now = NOW
        val tokens = InMemoryTokenStore(refresh = "ref-1")
        val settings = InMemorySettingsStore()
        var tokenRequests = 0
        val auth = manager(
            tokens = tokens,
            settings = settings,
            clock = { now },
        ) {
            tokenRequests += 1
            json(
                HttpStatusCode.OK,
                """{"access_token":"acc-$tokenRequests","expires_in":120}""",
            )
        }

        assertEquals("acc-1", auth.accessToken())
        // 120s token minus the 60s expiry margin is valid for 60s.
        now += 61_000L
        assertEquals("acc-2", auth.accessToken())
        assertEquals(2, tokenRequests)
    }

    @Test
    fun invalidGrantClearsTheTokenAndRequiresReauth() = runTest {
        val tokens = InMemoryTokenStore(refresh = "stale")
        val settings = InMemorySettingsStore(DriveSettings(email = "warung@example.com"))
        val auth = manager(tokens = tokens, settings = settings) {
            json(HttpStatusCode.BadRequest, """{"error":"invalid_grant"}""")
        }

        val error = runCatching { auth.accessToken() }.exceptionOrNull()

        assertTrue(error is GoogleDriveReauthRequiredException)
        assertNull(tokens.refresh)
        assertTrue(settings.current.needsReauth)
        val state = auth.connectionState()
        assertFalse(state.connected)
        assertTrue(state.needsReauth)
    }

    @Test
    fun aTransientTokenFailureKeepsTheRefreshToken() = runTest {
        val tokens = InMemoryTokenStore(refresh = "ref-1")
        val settings = InMemorySettingsStore()
        val auth = manager(tokens = tokens, settings = settings) {
            json(HttpStatusCode.ServiceUnavailable, """{"error":"temporarily_unavailable"}""")
        }

        val error = runCatching { auth.accessToken() }.exceptionOrNull()

        assertTrue(error is GoogleDriveTransientException)
        assertEquals("ref-1", tokens.refresh)
        assertFalse(settings.current.needsReauth)
        assertTrue(auth.connectionState().connected)
    }

    @Test
    fun exchangeWithoutOfflineConsentFailsInsteadOfStoringABrokenAccount() = runTest {
        val tokens = InMemoryTokenStore()
        val settings = InMemorySettingsStore()
        val auth = manager(tokens = tokens, settings = settings) {
            json(HttpStatusCode.OK, """{"access_token":"acc-1","expires_in":3600}""")
        }

        val result = auth.exchangeCode("code-1", "verifier-1")

        assertTrue(result is GoogleDriveConnectResult.Failed)
        assertTrue((result as GoogleDriveConnectResult.Failed).message.contains("offline"))
        assertNull(tokens.refresh)
        assertFalse(auth.connectionState().connected)
    }

    @Test
    fun disconnectClearsAccountButKeepsScheduleAndLabel() = runTest {
        val tokens = InMemoryTokenStore(refresh = "ref-1")
        val settings = InMemorySettingsStore(
            DriveSettings(
                email = "warung@example.com",
                lastSyncAt = NOW,
                lastBackupAt = NOW,
                backupFrequency = BackupFrequency.Weekly,
                backupEnabled = false,
                wifiOnly = false,
                deviceLabel = "Kasir 1",
            ),
        )
        val auth = manager(tokens = tokens, settings = settings) { error("no request expected") }

        auth.disconnect()

        assertNull(tokens.refresh)
        assertNull(settings.current.email)
        assertFalse(settings.current.needsReauth)
        assertNull(settings.current.lastSyncAt)
        assertNull(settings.current.lastBackupAt)
        assertEquals(BackupFrequency.Weekly, settings.current.backupFrequency)
        assertFalse(settings.current.backupEnabled)
        assertFalse(settings.current.wifiOnly)
        assertEquals("Kasir 1", settings.current.deviceLabel)
    }

    @Test
    fun authorizationStateIsRandomUrlSafeAndLongEnough() {
        val first = newAuthorizationState()
        val second = newAuthorizationState()

        assertTrue("state was only ${first.length} chars", first.length >= 43)
        assertTrue(first, first.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertFalse(first == second)
    }

    @Test
    fun authorizationStateMustEchoTheValueThisSessionSent() {
        assertTrue(authorizationStateMatches("abc123", "abc123"))
        assertFalse(authorizationStateMatches("abc123", "other"))
        assertFalse(authorizationStateMatches("abc123", null))
        assertFalse(authorizationStateMatches(null, "abc123"))
        assertFalse(authorizationStateMatches("", ""))
        assertFalse(authorizationStateMatches(null, null))
    }

    @Test
    fun completeAuthorizationReturnsCancelledWhenTheUserBacksOut() = runTest {
        val auth = manager { error("no request expected") }

        assertEquals(
            GoogleDriveConnectResult.Cancelled,
            auth.completeAuthorization(Activity.RESULT_CANCELED, null),
        )
    }

    @Test
    fun authorizationIntentFailsGracefullyWhenNoBrowserIsInstalled() = runTest {
        val auth = manager { error("no request expected") }

        // Robolectric has no browser package, which matches a stripped device.
        // Returning null lets the UI explain the problem instead of crashing.
        assertNull(auth.authorizationIntent())
    }

    private companion object {
        const val CLIENT_ID = "client-123.apps.googleusercontent.com"
        const val REDIRECT_SCHEME = "id.warung.monitor"
        const val NOW = 1_700_000_000_000L
    }
}
