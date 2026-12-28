package id.warung.monitor.drive

import android.content.Intent
import android.os.Build
import id.warung.monitor.core.database.SyncConflictEntity
import id.warung.monitor.core.database.SyncDao
import id.warung.monitor.data.DeviceIdSource
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.sync.GoogleDriveSyncEngine
import id.warung.monitor.feature.order.sync.GoogleDriveSyncException
import id.warung.monitor.feature.order.sync.GoogleDriveSyncOperations
import id.warung.monitor.feature.settings.domain.BackupFrequency
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupController
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupState
import id.warung.monitor.feature.settings.domain.GoogleDriveConflict
import id.warung.monitor.feature.settings.domain.GoogleDriveDevice
import id.warung.monitor.feature.settings.domain.GoogleDriveSyncOutcome
import java.io.IOException
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Production implementation of [GoogleDriveBackupController].
 *
 * Owns the UI-visible state, persists last-sync/last-backup timestamps and
 * schedules WorkManager. Rust remains the LWW/format authority and Room stays
 * the only database writer through [RustSyncTransferGateway].
 */
@Singleton
class GoogleDriveBackupControllerImpl @Inject constructor(
    private val auth: GoogleDriveAuth,
    private val settings: DriveSettingsStore,
    private val engine: GoogleDriveSyncOperations,
    private val syncDao: SyncDao,
    private val deviceIds: DeviceIdSource,
    private val scheduler: GoogleDriveWorkScheduler,
    private val clock: Clock,
) : GoogleDriveBackupController {

    private val _state = MutableStateFlow(GoogleDriveBackupState())
    override val state: StateFlow<GoogleDriveBackupState> = _state.asStateFlow()

    private val actions = Mutex()

    override suspend fun refresh() {
        val connection = auth.connectionState()
        val prefs = settings.read()
        val me = deviceIds.deviceId()
        val checkpoints = syncDao.allCheckpoints()
        val cutoff = clock.millis() - GoogleDriveSyncEngine.RETENTION_MILLIS
        val conflicts = syncDao.conflicts().filter { it.detectedAt >= cutoff }
        val currentLabel = prefs.deviceLabel.ifBlank { defaultDeviceLabel() }
        val devices = buildList {
            add(
                GoogleDriveDevice(
                    id = me,
                    label = currentLabel,
                    isCurrent = true,
                    lastSyncedAt = checkpoints.firstOrNull { it.deviceId == me }
                        ?.lastSyncedAt
                        ?.takeIf { it > 0L }
                        ?: prefs.lastSyncAt
                        ?: 0L,
                ),
            )
            checkpoints.asSequence()
                .filter { it.deviceId != me }
                .sortedByDescending { it.lastSyncedAt }
                .forEach { checkpoint ->
                    add(
                        GoogleDriveDevice(
                            id = checkpoint.deviceId,
                            label = checkpoint.deviceId,
                            isCurrent = false,
                            lastSyncedAt = checkpoint.lastSyncedAt,
                        ),
                    )
                }
        }
        _state.update { current ->
            current.copy(
                loading = false,
                configured = connection.configured,
                connected = connection.connected,
                email = connection.email,
                needsReauth = connection.needsReauth,
                lastSyncAt = prefs.lastSyncAt,
                lastBackupAt = prefs.lastBackupAt,
                backupFrequency = prefs.backupFrequency,
                backupEnabled = prefs.backupEnabled,
                wifiOnly = prefs.wifiOnly,
                deviceLabel = prefs.deviceLabel,
                currentDeviceId = me,
                devices = devices,
                conflicts = conflicts.map(SyncConflictEntity::toDomain),
            )
        }
    }

    override suspend fun onAppOpened() {
        refresh()
        val connection = auth.connectionState()
        if (!connection.configured || !connection.connected) {
            scheduler.cancelSyncWork()
            scheduler.cancelBackup()
            return
        }
        scheduler.ensurePeriodicSync()
        scheduler.enqueueImmediateSync()
        val prefs = settings.read()
        scheduler.ensureBackup(prefs.backupFrequency, prefs.wifiOnly, prefs.backupEnabled)
    }

    override fun authorizationIntent(): Intent? {
        val intent = auth.authorizationIntent()
        if (intent == null) {
            _state.update {
                it.copy(lastError = "Tidak ada browser yang bisa dipakai untuk login Google")
            }
        }
        return intent
    }

    override suspend fun completeAuthorization(resultCode: Int, data: Intent?): Boolean =
        actions.withLock {
            when (val result = auth.completeAuthorization(resultCode, data)) {
                is GoogleDriveConnectResult.Connected -> {
                    refresh()
                    scheduleConnectedWork()
                    _state.update {
                        it.copy(message = "Akun Google terhubung", lastError = null)
                    }
                    true
                }

                GoogleDriveConnectResult.Cancelled -> {
                    _state.update { it.copy(message = "Login dibatalkan") }
                    false
                }

                is GoogleDriveConnectResult.Failed -> {
                    refresh()
                    _state.update {
                        it.copy(
                            lastError = result.message,
                            needsReauth = it.needsReauth || result.needsReauth,
                        )
                    }
                    false
                }
            }
        }

    override suspend fun syncNow(): GoogleDriveSyncOutcome = actions.withLock {
        val connection = auth.connectionState()
        if (!connection.connected) {
            refresh()
            return@withLock if (connection.needsReauth) {
                GoogleDriveSyncOutcome.NeedsReauth
            } else {
                GoogleDriveSyncOutcome.NotConnected
            }
        }
        _state.update { it.copy(syncing = true, lastError = null, message = null) }
        val startedAt = clock.millis()
        val outcome = try {
            val report = engine.sync()
            settings.setLastSyncAt(startedAt)
            val message = buildString {
                append("Sinkron selesai")
                if (report.uploadedChanges > 0) append(" • ${report.uploadedChanges} unggah")
                if (report.downloadedChanges > 0) append(" • ${report.downloadedChanges} unduh")
                if (report.conflictsRecorded > 0) append(" • ${report.conflictsRecorded} konflik")
                if (report.fullResync) append(" • sinkron ulang penuh")
            }
            _state.update {
                it.copy(syncing = false, lastSyncAt = startedAt, message = message)
            }
            GoogleDriveSyncOutcome.Success
        } catch (error: CancellationException) {
            _state.update { it.copy(syncing = false) }
            throw error
        } catch (error: Throwable) {
            val mapped = mapFailure(error)
            if (mapped.outcome == GoogleDriveSyncOutcome.NeedsReauth) {
                runCatching { settings.setNeedsReauth(true) }
            }
            _state.update { it.copy(syncing = false, lastError = mapped.message) }
            mapped.outcome
        }
        refresh()
        outcome
    }

    override suspend fun backupNow(): GoogleDriveSyncOutcome = actions.withLock {
        val connection = auth.connectionState()
        if (!connection.connected) {
            refresh()
            return@withLock if (connection.needsReauth) {
                GoogleDriveSyncOutcome.NeedsReauth
            } else {
                GoogleDriveSyncOutcome.NotConnected
            }
        }
        _state.update { it.copy(backingUp = true, lastError = null, message = null) }
        val startedAt = clock.millis()
        val outcome = try {
            val report = engine.backup()
            settings.setLastBackupAt(startedAt)
            _state.update {
                it.copy(
                    backingUp = false,
                    lastBackupAt = startedAt,
                    message = "Backup selesai: ${report.fileName}",
                )
            }
            GoogleDriveSyncOutcome.Success
        } catch (error: CancellationException) {
            _state.update { it.copy(backingUp = false) }
            throw error
        } catch (error: Throwable) {
            val mapped = mapFailure(error)
            if (mapped.outcome == GoogleDriveSyncOutcome.NeedsReauth) {
                runCatching { settings.setNeedsReauth(true) }
            }
            _state.update { it.copy(backingUp = false, lastError = mapped.message) }
            mapped.outcome
        }
        refresh()
        outcome
    }

    override suspend fun disconnectAccount() {
        actions.withLock {
            auth.disconnect()
            syncDao.clearCheckpoints()
            scheduler.cancelSyncWork()
            scheduler.cancelBackup()
            refresh()
            _state.update { it.copy(message = "Akun Google diputuskan") }
        }
    }

    override suspend fun setBackupFrequency(frequency: BackupFrequency) {
        actions.withLock {
            settings.setBackupFrequency(frequency)
            refresh()
            rescheduleFromSettings()
        }
    }

    override suspend fun setBackupEnabled(enabled: Boolean) {
        actions.withLock {
            settings.setBackupEnabled(enabled)
            refresh()
            rescheduleFromSettings()
        }
    }

    override suspend fun setWifiOnly(wifiOnly: Boolean) {
        actions.withLock {
            settings.setWifiOnly(wifiOnly)
            refresh()
            rescheduleFromSettings()
        }
    }

    override suspend fun setDeviceLabel(label: String) {
        actions.withLock {
            settings.setDeviceLabel(label)
            refresh()
        }
    }

    override suspend fun rescheduleBackup() {
        val prefs = settings.read()
        val connection = auth.connectionState()
        if (!prefs.backupEnabled) {
            scheduler.cancelBackup()
        } else if (connection.connected) {
            scheduler.appendNextBackup(prefs.backupFrequency, prefs.wifiOnly, true)
        }
    }

    override fun dismissMessage() {
        _state.update { it.copy(message = null, lastError = null) }
    }

    private suspend fun scheduleConnectedWork() {
        scheduler.ensurePeriodicSync()
        scheduler.enqueueImmediateSync()
        val prefs = settings.read()
        scheduler.replaceBackup(prefs.backupFrequency, prefs.wifiOnly, prefs.backupEnabled)
    }

    private suspend fun rescheduleFromSettings() {
        val connection = auth.connectionState()
        val prefs = settings.read()
        if (connection.connected) {
            scheduler.replaceBackup(prefs.backupFrequency, prefs.wifiOnly, prefs.backupEnabled)
        } else if (!prefs.backupEnabled) {
            scheduler.cancelBackup()
        }
    }

    private fun mapFailure(error: Throwable): MappedFailure = when (error) {
        is GoogleDriveReauthRequiredException -> MappedFailure(
            GoogleDriveSyncOutcome.NeedsReauth,
            error.message ?: "Perlu hubungkan ulang akun Google",
        )

        is GoogleDriveTransientException -> MappedFailure(
            GoogleDriveSyncOutcome.Retryable,
            error.message ?: "Tidak dapat menghubungi Google",
        )

        is GoogleDrivePermanentException -> MappedFailure(
            GoogleDriveSyncOutcome.Permanent,
            error.message ?: "Permintaan Google Drive gagal",
        )

        is GoogleDriveSyncException -> MappedFailure(
            GoogleDriveSyncOutcome.Permanent,
            error.message ?: "File sinkronisasi tidak valid",
        )

        is TransferFailure -> MappedFailure(
            GoogleDriveSyncOutcome.Permanent,
            error.message ?: "Sinkronisasi gagal",
        )

        is IOException -> MappedFailure(
            GoogleDriveSyncOutcome.Retryable,
            "Tidak dapat menghubungi Google",
        )

        else -> MappedFailure(
            GoogleDriveSyncOutcome.Permanent,
            error.message?.takeIf { it.isNotBlank() } ?: "Sinkronisasi gagal",
        )
    }

    private fun defaultDeviceLabel(): String {
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        return when {
            model.isEmpty() -> "HP ini"
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }

    private data class MappedFailure(
        val outcome: GoogleDriveSyncOutcome,
        val message: String,
    )
}

private fun SyncConflictEntity.toDomain(): GoogleDriveConflict = GoogleDriveConflict(
    tableName = tableName,
    rowKey = rowKey,
    localUpdatedAt = localUpdatedAt,
    remoteUpdatedAt = remoteUpdatedAt,
    remoteDeviceId = remoteDeviceId,
    winner = winner,
    detectedAt = detectedAt,
)
