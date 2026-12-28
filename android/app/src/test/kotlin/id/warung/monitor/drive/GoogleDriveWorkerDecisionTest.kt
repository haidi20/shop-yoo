package id.warung.monitor.drive

import id.warung.monitor.feature.settings.domain.GoogleDriveSyncOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveWorkerDecisionTest {

    @Test
    fun onlyTransientOutcomesRetryTheSyncWorker() {
        for (outcome in GoogleDriveSyncOutcome.entries) {
            val expected = if (outcome == GoogleDriveSyncOutcome.Retryable) {
                GoogleDriveWorkerDecision.Retry
            } else {
                GoogleDriveWorkerDecision.Done
            }
            assertEquals(outcome.name, expected, syncWorkerDecision(outcome))
        }
    }

    @Test
    fun onlyTransientOutcomesRetryTheBackupWorker() {
        for (outcome in GoogleDriveSyncOutcome.entries) {
            val expected = if (outcome == GoogleDriveSyncOutcome.Retryable) {
                GoogleDriveWorkerDecision.Retry
            } else {
                GoogleDriveWorkerDecision.Done
            }
            assertEquals(outcome.name, expected, backupWorkerDecision(outcome))
        }
    }

    @Test
    fun backupReschedulesAfterDoneOutcomesExceptNotConnected() {
        assertTrue(shouldRescheduleBackup(GoogleDriveSyncOutcome.Success))
        assertTrue(shouldRescheduleBackup(GoogleDriveSyncOutcome.NeedsReauth))
        assertTrue(shouldRescheduleBackup(GoogleDriveSyncOutcome.Permanent))
        assertFalse(shouldRescheduleBackup(GoogleDriveSyncOutcome.Retryable))
        assertFalse(shouldRescheduleBackup(GoogleDriveSyncOutcome.NotConnected))
    }
}
