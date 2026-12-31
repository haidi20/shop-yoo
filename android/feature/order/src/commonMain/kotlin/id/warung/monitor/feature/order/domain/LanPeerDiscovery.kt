package id.warung.monitor.feature.order.domain

/**
 * Finds receivers advertising `_shopyoo._tcp` on the local network.
 *
 * Android implements this with `NsdManager`; iOS uses `NWBrowser`. Failures
 * are reported as an empty list, never as an exception: a router that blocks
 * multicast is a normal state and the manual `alamat:port` box still works.
 */
interface LanPeerDiscovery {
    /**
     * Scans for up to [timeoutMillis] and returns every peer that answered.
     *
     * [onPeer] fires as each peer resolves so the list can fill in while the
     * scan is still running.
     */
    suspend fun discover(
        timeoutMillis: Long = DEFAULT_DISCOVERY_MILLIS,
        onPeer: (LanDiscovery.Peer) -> Unit = {},
    ): List<LanDiscovery.Peer>

    companion object {
        /** Long enough for a busy shop Wi-Fi, short enough to keep the screen responsive. */
        const val DEFAULT_DISCOVERY_MILLIS: Long = 8_000L
    }
}
