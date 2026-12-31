package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanDiscoveryTest {

    @Test
    fun the_instance_name_carries_the_store_the_model_and_a_session_id() {
        assertEquals(
            "Warung A - SM-A176B 7f3c",
            LanDiscovery.instanceName("Warung A", "SM-A176B", "7f3c"),
        )
    }

    @Test
    fun a_blank_store_or_model_still_yields_a_readable_name() {
        assertEquals("Warung - Android 1a2b", LanDiscovery.instanceName("  ", "", "1a2b"))
        assertEquals("Warung - Pixel 8", LanDiscovery.instanceName("", "Pixel 8", ""))
    }

    @Test
    fun long_names_and_noisy_session_ids_are_trimmed() {
        val name = LanDiscovery.instanceName(
            storeName = "Warung Pempek Sangat Panjang Sekali Namanya",
            model = "SM-A176B",
            sessionId = "ab-cd/ef09876",
        )

        assertTrue(name.startsWith("Warung Pempek Sangat Pan"))
        assertTrue(name.endsWith(" abcd"))
        assertFalse(name.contains("/"))
    }

    @Test
    fun the_txt_record_is_minimal_and_self_identifying() {
        val txt = LanDiscovery.txtRecord()

        assertEquals(mapOf("v" to "1", "proto" to "import"), txt)
        assertTrue(LanDiscovery.acceptsTxt(txt))
        assertFalse(LanDiscovery.acceptsTxt(mapOf("v" to "2", "proto" to "import")))
        assertFalse(LanDiscovery.acceptsTxt(mapOf("v" to "1", "proto" to "mirror")))
        assertFalse(LanDiscovery.acceptsTxt(emptyMap()))
    }

    @Test
    fun the_manual_fallback_picks_the_first_reachable_ipv4() {
        val candidates = listOf(
            LanDiscovery.AddressCandidate("127.0.0.1", "lo", isLoopback = true),
            LanDiscovery.AddressCandidate("169.254.10.2", "en0", isLinkLocal = true),
            LanDiscovery.AddressCandidate("fe80::1", "en0"),
            LanDiscovery.AddressCandidate("192.168.1.24", "wlan0"),
        )

        assertEquals("192.168.1.24", LanDiscovery.pickIpv4(candidates))
        assertNull(LanDiscovery.pickIpv4(candidates.dropLast(1)))
    }

    @Test
    fun only_dotted_quad_ipv4_literals_are_accepted() {
        assertTrue(LanDiscovery.isIpv4("192.168.43.1"))
        assertTrue(LanDiscovery.isIpv4("0.0.0.0"))
        assertFalse(LanDiscovery.isIpv4("256.1.1.1"))
        assertFalse(LanDiscovery.isIpv4("192.168.1"))
        assertFalse(LanDiscovery.isIpv4("192.168.1.1.1"))
        assertFalse(LanDiscovery.isIpv4("receiver.local"))
        assertFalse(LanDiscovery.isIpv4("192.168..1"))
    }

    @Test
    fun txt_record_round_trips_through_bonjour_bytes() {
        val txt = LanDiscovery.txtRecord()
        val bytes = LanDiscovery.encodeTxt(txt)

        assertEquals(txt, LanDiscovery.decodeTxt(bytes))
        // One length byte plus "v=1" (4) and one plus "proto=import" (13).
        assertEquals(4 + 13, bytes.size)
    }

    @Test
    fun a_malformed_txt_record_is_read_as_far_as_possible() {
        val good = LanDiscovery.encodeTxt(LanDiscovery.txtRecord())
        // A trailing length byte with no room for its entry must not throw.
        val truncated = good + byteArrayOf(9)
        assertEquals(LanDiscovery.txtRecord(), LanDiscovery.decodeTxt(truncated))

        // An entry without '=' carries no key and is skipped, not kept as "".
        assertEquals(
            mapOf("v" to "1"),
            LanDiscovery.decodeTxt(
                byteArrayOf(
                    3,
                    'v'.code.toByte(),
                    '='.code.toByte(),
                    '1'.code.toByte(),
                    0,
                    3,
                    'x'.code.toByte(),
                    'y'.code.toByte(),
                    'z'.code.toByte(),
                ),
            ),
        )
    }

    @Test
    fun an_unencodable_txt_entry_is_dropped_instead_of_corrupting_the_record() {
        val long = "note" to "x".repeat(300)
        assertEquals(
            LanDiscovery.txtRecord(),
            LanDiscovery.decodeTxt(LanDiscovery.encodeTxt(LanDiscovery.txtRecord() + long)),
        )
        assertTrue(LanDiscovery.encodeTxt(mapOf("" to "value")).isEmpty())
    }

    @Test
    fun a_typed_address_becomes_a_manual_peer() {
        assertEquals(
            LanDiscovery.Peer(name = "192.168.43.1:8080", host = "192.168.43.1", port = 8080, manual = true),
            LanDiscovery.manualPeer(" 192.168.43.1:8080 "),
        )
        assertNull(LanDiscovery.manualPeer("192.168.43.1"))
    }
}
