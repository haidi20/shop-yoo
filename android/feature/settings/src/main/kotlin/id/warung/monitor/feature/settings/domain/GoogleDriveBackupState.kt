package id.warung.monitor.feature.settings.domain

import android.content.Intent
import kotlinx.coroutines.flow.StateFlow

/** Scheduled backup cadence; all schedules target around 02:00 device time. */
enum class BackupFrequency(val label: String) {
    Daily("Harian"),
    Weekly("Mingguan"),
    Monthly("Bulanan"),
    ;

    companion object {
        fun fromStored(value: String?): BackupFrequency =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: Monthly
    }
}

/** One device shown in the read-only sync device list. */
data class GoogleDriveDevice(
    val id: String,
    val label: String,
    val isCurrent: Boolean,
    val lastSyncedAt: Long,
)

/** One resolved LWW conflict kept for the 60-day local log. */
data class GoogleDriveConflict(
    val tableName: String,
    val rowKey: String,
    val localUpdatedAt: Long,
    val remoteUpdatedAt: Long,
    val remoteDeviceId: String,
    val winner: String,
    val detectedAt: Long,
)

/** Complete UI state for the Google Drive sync and backup screen. */
data class GoogleDriveBackupState(
    val loading: Boolean = true,
    val configured: Boolean = false,
    val connected: Boolean = false,
    val email: String? = null,
    val needsReauth: Boolean = false,
    val syncing: Boolean = false,
    val backingUp: Boolean = false,
    val lastSyncAt: Long? = null,
    val lastBackupAt: Long? = null,
    val backupFrequency: BackupFrequency = BackupFrequency.Monthly,
    val backupEnabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val deviceLabel: String = "",
    val currentDeviceId: String = "",
    val devices: List<GoogleDriveDevice> = emptyList(),
    val conflicts: List<GoogleDriveConflict> = emptyList(),
    val lastError: String? = null,
    val message: String? = null,
) {
    val busy: Boolean
        get() = syncing || backingUp

    val canSync: Boolean
        get() = configured && connected && !busy

    val canBackup: Boolean
        get() = configured && connected && !busy

    val canConnect: Boolean
        get() = configured && !busy
}

/** Whether an automatic sync/backup attempt should be retried by WorkManager. */
enum class GoogleDriveSyncOutcome {
    Success,
    Retryable,
    NeedsReauth,
    Permanent,
    NotConnected,
}

/**
 * UI-facing seam for Google Drive sync and backup.
 *
 * The production implementation lives in `app` and owns AppAuth, the Drive REST
 * client, WorkManager and Room bookkeeping. `feature:settings` only renders
 * [state] and forwards user actions, so the screen can be tested with a fake.
 */
interface GoogleDriveBackupController {
    val state: StateFlow<GoogleDriveBackupState>

    suspend fun refresh()

    /** Called once from `Application.onCreate` to schedule background work. */
    suspend fun onAppOpened()

    /** Returns the Custom Tabs authorization intent, or null when not configured. */
    fun authorizationIntent(): Intent?

    /** Exchanges the redirect result and returns true when an account is stored. */
    suspend fun completeAuthorization(resultCode: Int, data: Intent?): Boolean

    suspend fun syncNow(): GoogleDriveSyncOutcome

    suspend fun backupNow(): GoogleDriveSyncOutcome

    suspend fun disconnectAccount()

    suspend fun setBackupFrequency(frequency: BackupFrequency)

    suspend fun setBackupEnabled(enabled: Boolean)

    suspend fun setWifiOnly(wifiOnly: Boolean)

    suspend fun setDeviceLabel(label: String)

    /** Reschedules the next calendar backup after a worker run. */
    suspend fun rescheduleBackup()

    fun dismissMessage()
}
