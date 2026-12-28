package id.warung.monitor.drive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import id.warung.monitor.feature.settings.domain.BackupFrequency
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** WorkManager seam used by the controller and its tests. */
interface GoogleDriveWorkScheduler {
    fun ensurePeriodicSync()

    fun enqueueDebouncedSync()

    fun enqueueImmediateSync()

    fun cancelSyncWork()

    fun ensureBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean)

    fun replaceBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean)

    fun appendNextBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean)

    fun cancelBackup()
}

/** Pure calendar math for the 02:00 backup target. */
object BackupSchedule {
    const val HOUR: Int = 2
    const val MINUTE: Int = 0

    /**
     * Milliseconds from [nowMillis] to the next local 02:00 for [frequency].
     *
     * Daily uses today/tomorrow, Weekly the next Monday, and Monthly the first
     * of the next month, except when that target is still later today.
     */
    fun nextDelayMillis(frequency: BackupFrequency, nowMillis: Long, zoneId: ZoneId): Long {
        val now = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        fun atTwo(date: java.time.LocalDate) = date.atTime(HOUR, MINUTE).atZone(zoneId)
        val target = when (frequency) {
            BackupFrequency.Daily -> {
                val candidate = atTwo(now.toLocalDate())
                if (now.isBefore(candidate)) candidate else atTwo(now.toLocalDate().plusDays(1))
            }

            BackupFrequency.Weekly -> {
                val daysUntilMonday =
                    (DayOfWeek.MONDAY.value - now.dayOfWeek.value + 7) % 7
                val candidate = atTwo(now.toLocalDate().plusDays(daysUntilMonday.toLong()))
                if (now.isBefore(candidate)) {
                    candidate
                } else {
                    atTwo(candidate.toLocalDate().plusWeeks(1))
                }
            }

            BackupFrequency.Monthly -> {
                val firstOfMonth = now.toLocalDate().withDayOfMonth(1)
                val candidate = atTwo(firstOfMonth)
                if (now.isBefore(candidate)) candidate else atTwo(firstOfMonth.plusMonths(1))
            }
        }
        return (target.toInstant().toEpochMilli() - nowMillis).coerceAtLeast(1L)
    }
}

@Singleton
class AndroidGoogleDriveWorkScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val clock: Clock,
) : GoogleDriveWorkScheduler {

    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    override fun ensurePeriodicSync() {
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_SYNC_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<GoogleDriveSyncWorker>(SYNC_INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setConstraints(syncConstraints())
                .build(),
        )
    }

    override fun enqueueDebouncedSync() {
        workManager.enqueueUniqueWork(
            DEBOUNCED_SYNC_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<GoogleDriveSyncWorker>()
                .setConstraints(syncConstraints())
                .setInitialDelay(DEBOUNCE_SECONDS, TimeUnit.SECONDS)
                .build(),
        )
    }

    override fun enqueueImmediateSync() {
        workManager.enqueueUniqueWork(
            IMMEDIATE_SYNC_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<GoogleDriveSyncWorker>()
                .setConstraints(syncConstraints())
                .build(),
        )
    }

    override fun cancelSyncWork() {
        workManager.cancelUniqueWork(PERIODIC_SYNC_NAME)
        workManager.cancelUniqueWork(DEBOUNCED_SYNC_NAME)
        workManager.cancelUniqueWork(IMMEDIATE_SYNC_NAME)
    }

    override fun ensureBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
        if (!enabled) {
            cancelBackup()
            return
        }
        workManager.enqueueUniqueWork(
            BACKUP_NAME,
            ExistingWorkPolicy.KEEP,
            backupRequest(frequency, wifiOnly),
        )
    }

    override fun replaceBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
        if (!enabled) {
            cancelBackup()
            return
        }
        workManager.enqueueUniqueWork(
            BACKUP_NAME,
            ExistingWorkPolicy.REPLACE,
            backupRequest(frequency, wifiOnly),
        )
    }

    override fun appendNextBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
        if (!enabled) return
        workManager.enqueueUniqueWork(
            BACKUP_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            backupRequest(frequency, wifiOnly),
        )
    }

    override fun cancelBackup() {
        workManager.cancelUniqueWork(BACKUP_NAME)
    }

    private fun backupRequest(frequency: BackupFrequency, wifiOnly: Boolean): OneTimeWorkRequest {
        val delay = BackupSchedule.nextDelayMillis(frequency, clock.millis(), clock.zone)
        val network = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        return OneTimeWorkRequestBuilder<GoogleDriveBackupWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(network)
                    .build(),
            )
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun syncConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    companion object {
        const val SYNC_INTERVAL_MINUTES: Long = 15L
        const val DEBOUNCE_SECONDS: Long = 5L
        const val PERIODIC_SYNC_NAME: String = "google-drive-sync-periodic"
        const val DEBOUNCED_SYNC_NAME: String = "google-drive-sync-debounce"
        const val IMMEDIATE_SYNC_NAME: String = "google-drive-sync-now"
        const val BACKUP_NAME: String = "google-drive-backup"
    }
}
