package id.warung.monitor.feature.order.domain

import platform.Foundation.NSRecursiveLock

/** Recursive so a locked helper may call another locked one, like the JVM. */
internal actual class PlatformLock actual constructor() {
    private val lock = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
