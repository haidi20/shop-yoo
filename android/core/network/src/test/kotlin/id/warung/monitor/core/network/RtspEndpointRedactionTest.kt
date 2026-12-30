package id.warung.monitor.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The endpoint string is printed in errors and logs, so it must never leak the password. */
class RtspEndpointRedactionTest {

    @Test
    fun the_password_never_appears_in_the_endpoint_string() {
        val endpoint = RtspEndpoint(
            host = "192.168.1.10",
            port = 554,
            path = "/Streaming/Channels/101",
            username = "admin",
            secret = "rahasia123".toCharArray(),
        )

        val text = endpoint.toString()

        assertFalse("password leaked: $text", "rahasia123" in text)
        assertTrue(text, "***" in text)
        assertTrue(text, "192.168.1.10" in text)
    }

    @Test
    fun an_endpoint_without_credentials_stays_readable() {
        val endpoint = RtspEndpoint(host = "10.0.0.5", port = 554, path = "/stream")

        val text = endpoint.toString()

        assertEquals(
            "RtspEndpoint(host=10.0.0.5, port=554, path=/stream, username=-, secret=-)",
            text,
        )
    }

    @Test
    fun an_empty_password_is_not_shown_as_a_secret() {
        val endpoint = RtspEndpoint(
            host = "10.0.0.5",
            port = 554,
            path = "/stream",
            username = "admin",
            secret = CharArray(0),
        )

        assertTrue(endpoint.toString(), "secret=-" in endpoint.toString())
    }
}
