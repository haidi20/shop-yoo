package id.warung.monitor.drive

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupController
import id.warung.monitor.feature.settings.domain.GoogleDriveSyncOutcome
import kotlinx.coroutines.CancellationException

internal enum class GoogleDriveWorkerDecision { Done, Retry }

internal fun syncWorkerDecision(outcome: GoogleDriveSyncOutcome): GoogleDriveWorkerDecision =
    if (outcome == GoogleDriveSyncOutcome.Retryable) {
        GoogleDriveWorkerDecision.Retry
    } else {
        GoogleDriveWorkerDecision.Done
    }

internal fun backupWorkerDecision(outcome: GoogleDriveSyncOutcome): GoogleDriveWorkerDecision =
    if (outcome == GoogleDriveSyncOutcome.Retryable) {
        GoogleDriveWorkerDecision.Retry
    } else {
        GoogleDriveWorkerDecision.Done
    }

internal fun shouldRescheduleBackup(outcome: GoogleDriveSyncOutcome): Boolean = when (outcome) {
    GoogleDriveSyncOutcome.Success,
    GoogleDriveSyncOutcome.NeedsReauth,
    GoogleDriveSyncOutcome.Permanent,
    -> true

    GoogleDriveSyncOutcome.Retryable,
    GoogleDriveSyncOutcome.NotConnected,
    -> false
}

/** One incremental sync run (push local, pull remote, prune). */
@HiltWorker
class GoogleDriveSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val controller: GoogleDriveBackupController,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val outcome = try {
            controller.syncNow()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return Result.retry()
        }
        return when (syncWorkerDecision(outcome)) {
            GoogleDriveWorkerDecision.Done -> Result.success()
            GoogleDriveWorkerDecision.Retry -> Result.retry()
        }
    }
}

/** One scheduled snapshot backup; reschedules the next 02:00 run. */
@HiltWorker
class GoogleDriveBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val controller: GoogleDriveBackupController,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val outcome = try {
            controller.backupNow()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return Result.retry()
        }
        if (shouldRescheduleBackup(outcome)) {
            runCatching { controller.rescheduleBackup() }
        }
        return when (backupWorkerDecision(outcome)) {
            GoogleDriveWorkerDecision.Done -> Result.success()
            GoogleDriveWorkerDecision.Retry -> Result.retry()
        }
    }
}
