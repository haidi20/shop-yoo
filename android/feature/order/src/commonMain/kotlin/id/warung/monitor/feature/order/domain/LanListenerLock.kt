package id.warung.monitor.feature.order.domain

/**
 * Mutual exclusion for the LAN listener lifecycle.
 *
 * The `start()` coroutine, the Compose `pause()`, and the NSD callback all
 * touch the same "which server is bound" fields. `synchronized` does not
 * exist on Kotlin/Native, so the lock is this thin public wrapper over the
 * platform seam instead of a duplicate per-platform field.
 */
class LanListenerLock {
    private val lock = PlatformLock()

    fun <T> withLock(block: () -> T): T = lock.withLock(block)
}
