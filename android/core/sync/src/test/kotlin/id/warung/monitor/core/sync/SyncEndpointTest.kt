package id.warung.monitor.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEndpointTest {

    @Test
    fun the_bearer_token_never_appears_in_the_endpoint_string() {
        val endpoint = SyncEndpoint("https://vps.example.id", "token-abc-123")

        val text = endpoint.toString()

        assertFalse("token leaked: $text", text.contains("token-abc-123"))
        assertTrue(text, text.contains("***"))
        assertTrue(text, text.contains("https://vps.example.id"))
    }

    @Test
    fun a_tokenless_endpoint_shows_a_placeholder() {
        val endpoint = SyncEndpoint("https://vps.example.id/", token = null)

        assertEquals("SyncEndpoint(baseUrl=https://vps.example.id/, token=-)", endpoint.toString())
    }
}
