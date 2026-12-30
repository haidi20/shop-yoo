package id.warung.monitor.feature.order.domain

/**
 * Mutual exclusion for the small pure-Kotlin state objects that are read from
 * several threads at once.
 *
 * The Ktor receiver answers requests on its own worker threads while the UI
 * reads a snapshot, so the bookkeeping must be guarded. `synchronized` does not
 * exist on Kotlin/Native, hence this expect/actual seam instead of duplicating
 * the rule per platform.
 */
internal expect class PlatformLock() {
    fun <T> withLock(block: () -> T): T
}
