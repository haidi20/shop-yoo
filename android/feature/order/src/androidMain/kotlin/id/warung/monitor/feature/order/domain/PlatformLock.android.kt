package id.warung.monitor.feature.order.domain

/** JVM monitor, same reentrant behaviour as the iOS `NSRecursiveLock`. */
internal actual class PlatformLock actual constructor() {
    private val monitor = Any()

    actual fun <T> withLock(block: () -> T): T = synchronized(monitor, block)
}
