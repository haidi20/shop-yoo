package id.warung.monitor.drive

import id.warung.monitor.feature.settings.domain.BackupFrequency
import org.junit.Assert.assertEquals
import org.junit.Test

class GoogleDriveSyncTriggerTest {

    private class RecordingScheduler : GoogleDriveWorkScheduler {
        var debounced = 0
        var periodic = 0
        var immediate = 0
        var cancelSync = 0
        var ensureBackup = 0
        var replaceBackup = 0
        var appendBackup = 0
        var cancelBackup = 0
        var fail = false

        override fun ensurePeriodicSync() {
            periodic += 1
            if (fail) error("boom")
        }

        override fun enqueueDebouncedSync() {
            debounced += 1
            if (fail) error("boom")
        }

        override fun enqueueImmediateSync() {
            immediate += 1
        }

        override fun cancelSyncWork() {
            cancelSync += 1
        }

        override fun ensureBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
            ensureBackup += 1
        }

        override fun replaceBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
            replaceBackup += 1
        }

        override fun appendNextBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
            appendBackup += 1
        }

        override fun cancelBackup() {
            cancelBackup += 1
        }
    }

    @Test
    fun requestSyncEnqueuesTheDebouncedWorker() {
        val scheduler = RecordingScheduler()

        GoogleDriveSyncTrigger(scheduler).requestSync()

        assertEquals(1, scheduler.debounced)
    }

    @Test
    fun aSchedulerFailureNeverBreaksTheSave() {
        val scheduler = RecordingScheduler().apply { fail = true }

        GoogleDriveSyncTrigger(scheduler).requestSync()

        assertEquals(1, scheduler.debounced)
    }
}
