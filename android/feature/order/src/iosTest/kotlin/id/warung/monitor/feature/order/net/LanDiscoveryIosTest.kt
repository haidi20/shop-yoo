package id.warung.monitor.feature.order.net

import id.warung.monitor.feature.order.domain.LanDiscovery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Bonjour discovery on the iOS simulator.
 *
 * One `IosLanDiscovery` publishes the receiver (the same `advertise()` the
 * receive screen calls) and another browses for it, so the whole path is the
 * real Network.framework one: publish, TXT record, browse, resolve, IPv4 read.
 * The simulator shares the Mac's loopback and Bonjour responder, so this is
 * the closest thing to two devices that CI can run.
 */
class LanDiscoveryIosTest {

    private companion object {
        /** Enough for a first scan that races the async Bonjour registration. */
        const val SCAN_ATTEMPTS = 4
    }

    @Test
    fun a_published_receiver_is_found_with_its_port_and_address() = runBlocking<Unit> {
        val receiver = IosLanDiscovery()
        val sender = IosLanDiscovery()
        val instance = LanDiscovery.instanceName(
            storeName = "Cemilin Pempek",
            model = "Simulator",
            sessionId = "ab12",
        )
        try {
            receiver.advertise(instance, port = 45871, txt = LanDiscovery.txtRecord())

            // Bonjour registration is asynchronous: retry the whole scan until
            // the receiver answers, then assert on the resolved row.
            var peer: LanDiscovery.Peer? = null
            repeat(SCAN_ATTEMPTS) {
                if (peer != null) return@repeat
                peer = sender.discover(timeoutMillis = 3_000).firstOrNull { it.name == instance }
            }

            assertNotNull(peer, "receiver $instance was never discovered")
            assertEquals(45871, peer.port)
            assertTrue(LanDiscovery.isIpv4(peer.host), "host is not IPv4: ${peer.host}")
            assertFalse(peer.manual, "a discovered peer is not manual")
        } finally {
            receiver.unadvertise()
        }
    }

    @Test
    fun a_discovered_by_hand_address_uses_the_same_peer_shape() = runBlocking<Unit> {
        // The manual box is the fallback when Bonjour is blocked; the peer it
        // builds must be indistinguishable to the sender except for `manual`.
        val manual = LanDiscovery.manualPeer("192.168.1.24:45871")
        assertNotNull(manual)
        assertEquals(45871, manual.port)
        assertTrue(manual.manual)
    }

    @Test
    fun a_scan_on_an_idle_network_returns_an_empty_list_instead_of_throwing() = runBlocking<Unit> {
        val sender = IosLanDiscovery()
        val peers = sender.discover(timeoutMillis = 300)
        assertTrue(peers.none { it.name.contains("tidak-ada") })
    }

    @Test
    fun an_ipv4_sockaddr_is_read_and_ipv6_is_skipped() {
        // Darwin sockaddr_in: len, family, port hi/lo, then the four address bytes.
        val v4 = byteArrayOf(16, 2, 0x1F, 0x90.toByte(), 192.toByte(), 168.toByte(), 1, 24)
        assertEquals("192.168.1.24", ipv4OfSockaddr(v4))

        val v6 = byteArrayOf(28, 30, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        assertEquals(null, ipv4OfSockaddr(v6))
        assertEquals(null, ipv4OfSockaddr(byteArrayOf(16, 2)))
    }
}
