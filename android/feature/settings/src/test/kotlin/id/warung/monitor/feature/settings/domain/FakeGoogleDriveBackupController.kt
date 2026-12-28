package id.warung.monitor.feature.settings.domain

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** In-memory [GoogleDriveBackupController] that records every forwarded action. */
class FakeGoogleDriveBackupController(
    initial: GoogleDriveBackupState = GoogleDriveBackupState(loading = false),
) : GoogleDriveBackupController {

    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<GoogleDriveBackupState> = _state

    var refreshCount = 0
    var refreshThrows = false
    var authorizationIntentCalls = 0
    var authorizationIntentResult: Intent? = null
    val completed = mutableListOf<Pair<Int, Intent?>>()
    var completeThrows = false
    var syncCalls = 0
    var syncThrows = false
    var syncOutcome = GoogleDriveSyncOutcome.Success
    var backupCalls = 0
    var backupThrows = false
    var backupOutcome = GoogleDriveSyncOutcome.Success
    var disconnectCalls = 0
    val frequencies = mutableListOf<BackupFrequency>()
    val enabledChanges = mutableListOf<Boolean>()
    val wifiChanges = mutableListOf<Boolean>()
    val labels = mutableListOf<String>()
    var rescheduleCalls = 0
    var dismissCalls = 0

    fun updateState(transform: (GoogleDriveBackupState) -> GoogleDriveBackupState) {
        _state.update(transform)
    }

    override suspend fun refresh() {
        refreshCount += 1
        if (refreshThrows) error("refresh failed")
    }

    override suspend fun onAppOpened() = Unit

    override fun authorizationIntent(): Intent? {
        authorizationIntentCalls += 1
        return authorizationIntentResult
    }

    override suspend fun completeAuthorization(resultCode: Int, data: Intent?): Boolean {
        completed += resultCode to data
        if (completeThrows) error("authorization failed")
        return true
    }

    override suspend fun syncNow(): GoogleDriveSyncOutcome {
        syncCalls += 1
        if (syncThrows) error("sync failed")
        return syncOutcome
    }

    override suspend fun backupNow(): GoogleDriveSyncOutcome {
        backupCalls += 1
        if (backupThrows) error("backup failed")
        return backupOutcome
    }

    override suspend fun disconnectAccount() {
        disconnectCalls += 1
    }

    override suspend fun setBackupFrequency(frequency: BackupFrequency) {
        frequencies += frequency
    }

    override suspend fun setBackupEnabled(enabled: Boolean) {
        enabledChanges += enabled
    }

    override suspend fun setWifiOnly(wifiOnly: Boolean) {
        wifiChanges += wifiOnly
    }

    override suspend fun setDeviceLabel(label: String) {
        labels += label
    }

    override suspend fun rescheduleBackup() {
        rescheduleCalls += 1
    }

    override fun dismissMessage() {
        dismissCalls += 1
    }
}
