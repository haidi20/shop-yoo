package id.warung.monitor.feature.order.net

import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanPeerDiscovery
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDefaultRunLoopMode
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.create
import platform.Foundation.runMode
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.darwin.inet_ntop
import platform.posix.AF_INET
import platform.posix.INET_ADDRSTRLEN
import platform.posix.sockaddr_in

/**
 * iOS plumbing of the LAN discovery step, on Bonjour (`NSNetService`).
 *
 * Same contract as [AndroidLanDiscovery]: a blocked multicast, a refused
 * browse, or a service that never resolves yields "not found", never an
 * exception, so the manual `alamat:port` box stays usable on any router.
 *
 * `NSNetService` needs a running run loop, so one dedicated thread owns the
 * whole session: the browser, every resolve, and the delegates. Nothing here
 * touches the shared state from two threads.
 *
 * iOS only lets an app see `_shopyoo._tcp` on the local network when
 * `NSBonjourServices` lists it and `NSLocalNetworkUsageDescription` is set in
 * `Info.plist`; without both the browse silently returns nothing.
 */
class IosLanDiscovery : LanPeerDiscovery {

    private var publishing: Publishing? = null

    /**
     * Advertises this receiver so a sender can find it.
     *
     * `NSNetService.publish()` only works when the service is scheduled in a
     * running run loop, and the caller may be on any thread, so publishing owns
     * a thread with its own loop. Returns the service (the caller may read
     * `name` after Bonjour auto-renames a duplicate) or null when the service
     * could not be created. Failures later are silent: a receiver that cannot
     * advertise still works through the manual `alamat:port` box.
     */
    fun advertise(instanceName: String, port: Int, txt: Map<String, String>): NSNetService? {
        unadvertise()
        val service = NSNetService(
            domain = LOCAL_DOMAIN,
            type = LanTransferProtocol.SERVICE_TYPE,
            name = instanceName,
            port = port,
        )
        service.setTXTRecordData(LanDiscovery.encodeTxt(txt).toNSData())
        val run = Publishing(service)
        publishing = run
        run.start()
        return service
    }

    /** Stops advertising; safe when nothing is published. */
    fun unadvertise() {
        publishing?.cancel()
        publishing = null
    }

    /**
     * The `alamat` half of the manual fallback, or null when no IPv4 is up.
     *
     * Interfaces are read locally with `getifaddrs`; nothing is sent. The value
     * is display-only: Bonjour is what actually finds the receiver, and the
     * six-digit code still works when the address is hidden or wrong.
     *
     * `en0` (Wi-Fi) wins over anything else, so a phone that also has a
     * cellular or VPN address shows the one the other phone can actually reach.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun localIpv4(): String? = memScoped {
        val head = alloc<CPointerVar<ifaddrs>>()
        if (getifaddrs(head.ptr) != 0) return@memScoped null
        val buffer = allocArray<ByteVar>(INET_ADDRSTRLEN)
        try {
            var fallback: String? = null
            var node = head.value
            while (node != null) {
                val info = node.pointed
                val address = info.ifa_addr
                val name = info.ifa_name?.toKString().orEmpty()
                if (address != null && name != "lo0") {
                    val family = address.pointed.sa_family.toInt()
                    if (family == DARWIN_AF_INET) {
                        val ipv4 = address.reinterpret<sockaddr_in>().pointed.sin_addr
                        val text = inet_ntop(AF_INET, ipv4.ptr, buffer, INET_ADDRSTRLEN.convert())
                            ?.toKString()
                            ?.takeIf(LanDiscovery::isIpv4)
                        if (text != null) {
                            if (name == "en0") return@memScoped text
                            if (fallback == null) fallback = text
                        }
                    }
                }
                node = info.ifa_next
            }
            fallback
        } finally {
            freeifaddrs(head.value)
        }
    }

    /**
     * One publish run: schedule, publish, then keep the loop alive.
     *
     * Bonjour keeps the registration only while its run loop runs, so the
     * thread stays parked in short ticks until [cancel]. Ticks are bounded so
     * the stop flag is seen quickly instead of at the next Bonjour callback.
     */
    private class Publishing(private val service: NSNetService) {
        private var stopped = false

        fun cancel() {
            stopped = true
        }

        fun start() {
            NSThread.detachNewThreadWithBlock {
                val runLoop = NSRunLoop.currentRunLoop()
                service.scheduleInRunLoop(runLoop, NSDefaultRunLoopMode)
                service.publish()
                while (!stopped) {
                    runLoop.runMode(
                        NSDefaultRunLoopMode,
                        NSDate.dateWithTimeIntervalSinceNow(TICK_SECONDS),
                    )
                }
                service.stop()
                service.removeFromRunLoop(runLoop, NSDefaultRunLoopMode)
            }
        }
    }

    override suspend fun discover(
        timeoutMillis: Long,
        onPeer: (LanDiscovery.Peer) -> Unit,
    ): List<LanDiscovery.Peer> = suspendCancellableCoroutine { continuation ->
        val session = Session(timeoutMillis, onPeer) { peers ->
            if (continuation.isActive) continuation.resume(peers)
        }
        continuation.invokeOnCancellation { session.cancel() }
        session.start()
    }

    /**
     * One browse-and-resolve run, entirely on its own thread's run loop.
     *
     * Browse gives names only; each name is resolved to an address and port and
     * filtered by its TXT record, exactly like the Android path. Resolves happen
     * while browsing, so the whole scan still ends at [timeoutMillis]; a service
     * that fails to resolve is dropped instead of shown as a dead row.
     */
    private class Session(
        private val timeoutMillis: Long,
        private val onPeer: (LanDiscovery.Peer) -> Unit,
        private val onDone: (List<LanDiscovery.Peer>) -> Unit,
    ) {
        private val browserDelegate = BrowserDelegate()
        private val pending = ArrayDeque<NSNetService>()
        private val peers = mutableListOf<LanDiscovery.Peer>()
        private var cancelled = false
        /**
         * Bonjour name of the service being resolved.
         *
         * The delegate is handed a *different* `NSNetService` instance than the
         * one the browse returned, so identity (`===`) never matches on
         * Kotlin/Native. The name is unique on the local domain and is what the
         * browse result and the resolve callback both carry.
         */
        private var resolveWaitName: String? = null
        private var resolvedPeer: LanDiscovery.Peer? = null
        private var resolveFinished = false

        private val serviceDelegate = object : NSObject(), NSNetServiceDelegateProtocol {
            override fun netServiceDidResolveAddress(sender: NSNetService) {
                if (sender.name != resolveWaitName) return
                resolvedPeer = sender.toPeer()
                resolveFinished = true
            }

            override fun netService(sender: NSNetService, didNotResolve: Map<Any?, *>) {
                if (sender.name != resolveWaitName) return
                resolveFinished = true
            }
        }

        fun cancel() {
            // The run loop notices the flag within one 20 ms tick; the
            // continuation is already cancelled, so no result is delivered.
            cancelled = true
        }

        fun start() {
            NSThread.detachNewThreadWithBlock { run() }
        }

        fun add(service: NSNetService) {
            if (pending.any { it.name == service.name }) return
            if (peers.any { it.name == service.name }) return
            pending.addLast(service)
        }

        fun remove(service: NSNetService) {
            val name = service.name
            pending.removeAll { it.name == name }
            peers.removeAll { it.name == name }
        }

        private fun run() {
            val runLoop = NSRunLoop.currentRunLoop()
            browserDelegate.session = this
            val browser = NSNetServiceBrowser()
            browserDelegate.browser = browser
            browser.delegate = browserDelegate
            browser.scheduleInRunLoop(runLoop, NSDefaultRunLoopMode)
            browser.searchForServicesOfType(LanTransferProtocol.SERVICE_TYPE, LOCAL_DOMAIN)

            val deadline = nowMillis() + timeoutMillis
            while (!cancelled && nowMillis() < deadline) {
                drain(runLoop, deadline)
                // Wake as soon as a service shows up, not on the next tick of a
                // full timeout: the browse window is shared with the resolves.
                pump(runLoop) { cancelled || pending.isNotEmpty() || nowMillis() >= deadline }
            }
            // Browse results that arrived just before the deadline still count.
            drain(runLoop, deadline)

            browser.stop()
            browser.removeFromRunLoop(runLoop, NSDefaultRunLoopMode)
            onDone(peers.toList())
        }

        private fun drain(runLoop: NSRunLoop, deadline: Long) {
            while (pending.isNotEmpty() && !cancelled) {
                resolve(pending.removeFirst(), runLoop, deadline)
            }
        }

        private fun resolve(service: NSNetService, runLoop: NSRunLoop, deadline: Long) {
            resolveWaitName = service.name
            resolvedPeer = null
            resolveFinished = false
            service.delegate = serviceDelegate
            service.scheduleInRunLoop(runLoop, NSDefaultRunLoopMode)
            service.resolveWithTimeout(RESOLVE_TIMEOUT_SECONDS)
            val until = minOf(nowMillis() + RESOLVE_TIMEOUT_MILLIS, deadline)
            pump(runLoop) { resolveFinished || cancelled || nowMillis() >= until }
            service.stop()
            service.removeFromRunLoop(runLoop, NSDefaultRunLoopMode)
            resolveWaitName = null

            val peer = resolvedPeer ?: return
            if (peers.any { it.name == peer.name }) return
            peers.add(peer)
            onPeer(peer)
        }

        /** Runs the loop in short ticks so flags and the clock are checked often. */
        private fun pump(runLoop: NSRunLoop, until: () -> Boolean) {
            while (!until()) {
                runLoop.runMode(
                    NSDefaultRunLoopMode,
                    NSDate.dateWithTimeIntervalSinceNow(TICK_SECONDS),
                )
            }
        }

        private fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()
    }

    private class BrowserDelegate : NSObject(), NSNetServiceBrowserDelegateProtocol {
        var session: Session? = null
        var browser: NSNetServiceBrowser? = null

        @ObjCSignatureOverride
        override fun netServiceBrowser(
            browser: NSNetServiceBrowser,
            didFindService: NSNetService,
            moreComing: Boolean,
        ) {
            session?.add(didFindService)
        }

        @ObjCSignatureOverride
        override fun netServiceBrowser(
            browser: NSNetServiceBrowser,
            didRemoveService: NSNetService,
            moreComing: Boolean,
        ) {
            session?.remove(didRemoveService)
        }
    }

    companion object {
        private const val LOCAL_DOMAIN = "local."
        private const val TICK_SECONDS = 0.02
        private const val RESOLVE_TIMEOUT_SECONDS = 2.0
        private const val RESOLVE_TIMEOUT_MILLIS = 2_200L
    }
}

/** Reads the first IPv4 in the resolved addresses; IPv6-only peers are skipped. */
@OptIn(ExperimentalForeignApi::class)
internal fun NSNetService.toPeer(): LanDiscovery.Peer? {
    val name = name
    val port = port
    if (port <= 0 || port > 65_535) return null
    val txt = TXTRecordData()?.toByteArray()?.let(LanDiscovery::decodeTxt).orEmpty()
    // An empty TXT means the record did not travel; accept it so a receiver
    // published by an older build is still reachable. A present-but-wrong TXT
    // is a different app and must be ignored.
    if (txt.isNotEmpty() && !LanDiscovery.acceptsTxt(txt)) return null
    val host = addresses
        ?.asSequence()
        ?.mapNotNull { (it as? NSData)?.toByteArray() }
        ?.mapNotNull(::ipv4OfSockaddr)
        ?.firstOrNull()
        ?: return null
    return LanDiscovery.Peer(name = name, host = host, port = port.toInt())
}

/**
 * Dotted-quad IPv4 of a Darwin `sockaddr` datagram, or null.
 *
 * Darwin lays out `sa_len` then `sa_family`; `sockaddr_in` follows with the
 * port (network byte order) and the four address bytes. IPv6 entries are
 * skipped on purpose: the receiver always binds on a Wi-Fi IPv4, and IPv6
 * literals would need brackets in the manual address box.
 */
internal fun ipv4OfSockaddr(bytes: ByteArray): String? {
    if (bytes.size < 8) return null
    val family = bytes[1].toInt() and 0xFF
    if (family != DARWIN_AF_INET) return null
    return bytes.copyOfRange(4, 8).joinToString(".") { (it.toInt() and 0xFF).toString() }
}

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size <= 0) return ByteArray(0)
    val pointer = bytes?.reinterpret<ByteVar>() ?: return ByteArray(0)
    return pointer.readBytes(size)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ByteArray.toNSData(): NSData =
    usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }

private const val DARWIN_AF_INET = 2
