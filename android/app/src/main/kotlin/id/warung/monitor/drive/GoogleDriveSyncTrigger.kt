package id.warung.monitor.drive

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Debounced trigger after a local row becomes durable.
 *
 * Failures are swallowed because sync is optional; the next save, app start,
 * or periodic tick retries. The worker exits immediately when no account is
 * connected, so unconnected installs do no network work.
 */
@Singleton
class GoogleDriveSyncTrigger @Inject constructor(
    private val scheduler: GoogleDriveWorkScheduler,
) {
    fun requestSync() {
        runCatching { scheduler.enqueueDebouncedSync() }
    }
}
