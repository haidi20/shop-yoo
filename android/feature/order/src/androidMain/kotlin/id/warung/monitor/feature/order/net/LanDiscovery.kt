package id.warung.monitor.feature.order.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Android plumbing of the LAN discovery step.
 *
 * `NsdManager` register/discover, the multicast lock that Wi-Fi needs for
 * mDNS, and the local IPv4 read from `LinkProperties` (no `WifiManager`
 * address APIs, so no `NEARBY_WIFI_DEVICES`). Naming and address rules live in
 * [LanDiscovery]; this class performs the calls and maps failures to "not
 * found", never to an exception, because a blocked mDNS is a normal state.
 */
class AndroidLanDiscovery(private val context: Context) {

    private val nsd: NsdManager? =
        runCatching { context.getSystemService(NsdManager::class.java) }.getOrNull()

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var registrationName: String? = null

    /**
     * Registers `_shopyoo._tcp` for this receive session.
     *
     * Returns the registered service or null when NSD is unavailable or the
     * registration is refused (multicast blocked is common on shop and office
     * routers). The screen then shows `alamat:port` and the feature still
     * works; nothing here is allowed to fail the session.
     */
    suspend fun register(
        instanceName: String,
        port: Int,
        txt: Map<String, String> = LanDiscovery.txtRecord(),
    ): NsdServiceInfo? = withContext(Dispatchers.IO) {
        val manager = nsd ?: return@withContext null
        unregister()
        val info = NsdServiceInfo().apply {
            serviceName = instanceName
            serviceType = LanTransferProtocol.SERVICE_TYPE
            setPort(port)
            txt.forEach { (key, value) -> setAttribute(key, value) }
        }
        suspendCancellableCoroutine { continuation ->
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    if (continuation.isActive) continuation.resume(info)
                }

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (registrationListener === this) registrationListener = null
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            }
            registrationListener = listener
            registrationName = instanceName
            continuation.invokeOnCancellation {
                if (registrationListener === listener) registrationListener = null
                runCatching { manager.unregisterService(listener) }
            }
            val started = runCatching {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            }.isSuccess
            if (!started) {
                registrationListener = null
                registrationName = null
                continuation.resume(null)
            }
        }
    }

    /** Stops advertising this session; safe when not registered. */
    fun unregister() {
        val listener = registrationListener ?: return
        registrationListener = null
        registrationName = null
        nsd?.let { runCatching { it.unregisterService(listener) } }
    }

    /** The instance name mDNS actually accepted, or null when unavailable. */
    fun registeredName(): String? = registrationName

    /**
     * Finds receivers for [timeoutMillis] and returns whatever answered.
     *
     * Android allows one resolve at a time, so the list of services is kept
     * aside and resolved sequentially on a single background thread. A failed
     * resolve drops that row; a blocked multicast yields an empty list.
     */
    suspend fun discover(
        timeoutMillis: Long = DEFAULT_DISCOVERY_MILLIS,
        onPeer: (LanDiscovery.Peer) -> Unit = {},
    ): List<LanDiscovery.Peer> = withContext(Dispatchers.IO) {
        val manager = nsd ?: return@withContext emptyList()
        val found = ConcurrentHashMap<String, LanDiscovery.Peer>()
        val queue = java.util.concurrent.LinkedBlockingQueue<NsdServiceInfo>()
        val worker = Thread {
            while (true) {
                val info = runCatching { queue.take() }.getOrNull() ?: break
                if (info === STOP) break
                resolve(manager, info)?.let { peer ->
                    if (found.putIfAbsent(peer.name, peer) == null) onPeer(peer)
                }
            }
        }.apply {
            name = "lan-nsd-resolve"
            isDaemon = true
            start()
        }
        val lock = multicastLock()
        lock?.acquire()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                queue.offer(info)
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                info.serviceName?.let(found::remove)
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        try {
            val started = runCatching {
                manager.discoverServices(
                    LanTransferProtocol.SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    listener,
                )
            }.isSuccess
            if (!started) return@withContext emptyList()
            delay(timeoutMillis)
            runCatching { manager.stopServiceDiscovery(listener) }
            found.values.toList()
        } finally {
            queue.offer(STOP)
            lock?.let { runCatching { it.release() } }
        }
    }

    @Suppress("DEPRECATION") // hostAddresses is API 34+, minSdk is 29
    private fun resolve(manager: NsdManager, info: NsdServiceInfo): LanDiscovery.Peer? {
        val name = info.serviceName ?: return null
        val resolved = runBlockingResolve(manager, info) ?: return null
        val host = resolved.host?.hostAddress ?: return null
        if (resolved.port <= 0) return null
        val txt = buildMap {
            resolved.attributes.forEach { (key, raw) ->
                put(key, runCatching { String(raw, Charsets.UTF_8) }.getOrDefault(""))
            }
        }
        if (!LanDiscovery.acceptsTxt(txt)) return null
        return LanDiscovery.Peer(name = name, host = host, port = resolved.port)
    }

    @Suppress("DEPRECATION") // resolveService(info, listener) is the API 29 entry point
    private fun runBlockingResolve(
        manager: NsdManager,
        info: NsdServiceInfo,
    ): NsdServiceInfo? {
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = arrayOfNulls<NsdServiceInfo>(1)
        val listener = object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                result[0] = resolved
                latch.countDown()
            }

            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                latch.countDown()
            }
        }
        runCatching { manager.resolveService(info, listener) }.onFailure { return null }
        latch.await(RESOLVE_TIMEOUT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        return result[0]
    }

    /** Local IPv4 candidates, Wi-Fi interface first, for the manual fallback. */
    fun localAddresses(): List<LanDiscovery.AddressCandidate> = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: return emptyList()
        val active = manager.activeNetwork ?: return emptyList()
        val properties = manager.getLinkProperties(active) ?: return emptyList()
        properties.linkAddresses.map { it.toCandidate(properties.interfaceName) }
    }.getOrDefault(emptyList())

    /** The `alamat` half of the manual fallback; null when no Wi-Fi IPv4 exists. */
    fun localIpv4(): String? = LanDiscovery.pickIpv4(localAddresses())

    private fun LinkAddress.toCandidate(interfaceName: String?) = LanDiscovery.AddressCandidate(
        address = address.hostAddress.orEmpty().substringBefore('%'),
        interfaceName = interfaceName.orEmpty(),
        isLoopback = address.isLoopbackAddress,
        isLinkLocal = address is Inet4Address && address.isLinkLocalAddress,
    )

    private fun multicastLock(): WifiManager.MulticastLock? = runCatching {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        wifi?.createMulticastLock(MULTICAST_LOCK_TAG)?.apply { setReferenceCounted(false) }
    }.getOrNull()

    companion object {
        /** Long enough for one mDNS query round on a slow router. */
        const val DEFAULT_DISCOVERY_MILLIS: Long = 8_000L

        private const val RESOLVE_TIMEOUT_MILLIS = 2_000L
        private const val MULTICAST_LOCK_TAG = "shop-yoo-lan-transfer"

        private val STOP = NsdServiceInfo()
    }
}
