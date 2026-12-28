package id.warung.monitor.feature.settings.domain

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Drives the Google Drive sync and backup screen.
 *
 * The controller is the single owner of the persisted state and background
 * work; this view model only forwards user intents and triggers the immediate
 * refresh needed when the screen is reopened.
 */
@HiltViewModel
class GoogleDriveBackupViewModel @Inject constructor(
    private val controller: GoogleDriveBackupController,
) : ViewModel() {

    val state: StateFlow<GoogleDriveBackupState> = controller.state

    init {
        viewModelScope.launch { refreshQuietly() }
    }

    fun refresh() {
        launchAction { refreshQuietly() }
    }

    /** Returns the Custom Tabs intent, or null when Google login is unavailable. */
    fun authorizationIntent(): Intent? = controller.authorizationIntent()

    fun completeAuthorization(resultCode: Int, data: Intent?) {
        launchAction { controller.completeAuthorization(resultCode, data) }
    }

    fun syncNow() {
        if (state.value.busy) return
        launchAction { controller.syncNow() }
    }

    fun backupNow() {
        if (state.value.busy) return
        launchAction {
            val outcome = controller.backupNow()
            if (outcome == GoogleDriveSyncOutcome.Success) {
                controller.rescheduleBackup()
            }
        }
    }

    fun disconnectAccount() {
        launchAction { controller.disconnectAccount() }
    }

    fun setBackupFrequency(frequency: BackupFrequency) {
        launchAction { controller.setBackupFrequency(frequency) }
    }

    fun setBackupEnabled(enabled: Boolean) {
        launchAction { controller.setBackupEnabled(enabled) }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        launchAction { controller.setWifiOnly(wifiOnly) }
    }

    fun setDeviceLabel(label: String) {
        launchAction { controller.setDeviceLabel(label.trim()) }
    }

    fun dismissMessage() {
        controller.dismissMessage()
    }

    private suspend fun refreshQuietly() {
        try {
            controller.refresh()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            // The screen keeps the last known state; the controller reports
            // actionable failures itself. A read failure must not crash the UI.
        }
    }

    private fun launchAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Failures already land in controller.state.lastError.
            }
        }
    }
}
