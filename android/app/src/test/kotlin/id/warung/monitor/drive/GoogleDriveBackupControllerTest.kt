package id.warung.monitor.drive

import android.content.Intent
import id.warung.monitor.core.database.SyncCheckpointEntity
import id.warung.monitor.core.database.SyncConflictEntity
import id.warung.monitor.core.database.SyncDao
import id.warung.monitor.core.database.SyncTombstoneEntity
import id.warung.monitor.data.DeviceIdSource
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.sync.GoogleDriveBackupReport
import id.warung.monitor.feature.order.sync.GoogleDriveSyncEngine
import id.warung.monitor.feature.order.sync.GoogleDriveSyncException
import id.warung.monitor.feature.order.sync.GoogleDriveSyncOperations
import id.warung.monitor.feature.order.sync.GoogleDriveSyncReport
import id.warung.monitor.feature.settings.domain.BackupFrequency
import id.warung.monitor.feature.settings.domain.GoogleDriveSyncOutcome
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GoogleDriveBackupControllerTest {

    private class InMemorySettings(
        var current: DriveSettings = DriveSettings(),
    ) : DriveSettingsStore {
        override suspend fun read(): DriveSettings = current

        override suspend fun setEmail(email: String?) {
            current = current.copy(email = email)
        }

        override suspend fun setNeedsReauth(value: Boolean) {
            current = current.copy(needsReauth = value)
        }

        override suspend fun setLastSyncAt(value: Long) {
            current = current.copy(lastSyncAt = value)
        }

        override suspend fun setLastBackupAt(value: Long) {
            current = current.copy(lastBackupAt = value)
        }

        override suspend fun setBackupFrequency(frequency: BackupFrequency) {
            current = current.copy(backupFrequency = frequency)
        }

        override suspend fun setBackupEnabled(enabled: Boolean) {
            current = current.copy(backupEnabled = enabled)
        }

        override suspend fun setWifiOnly(wifiOnly: Boolean) {
            current = current.copy(wifiOnly = wifiOnly)
        }

        override suspend fun setDeviceLabel(label: String) {
            current = current.copy(deviceLabel = label.trim().take(40))
        }

        override suspend fun clearAccount() {
            current = current.copy(
                email = null,
                needsReauth = false,
                lastSyncAt = null,
                lastBackupAt = null,
            )
        }
    }

    private class MemorySyncDao : SyncDao {
        val checkpoints = linkedMapOf<String, SyncCheckpointEntity>()
        val tombstones = linkedMapOf<Pair<String, String>, SyncTombstoneEntity>()
        val conflictRows = mutableListOf<SyncConflictEntity>()

        override suspend fun checkpoint(deviceId: String): SyncCheckpointEntity? =
            checkpoints[deviceId]

        override suspend fun allCheckpoints(): List<SyncCheckpointEntity> =
            checkpoints.values.sortedBy { it.deviceId }

        override suspend fun saveCheckpoint(checkpoint: SyncCheckpointEntity) {
            checkpoints[checkpoint.deviceId] = checkpoint
        }

        override suspend fun clearCheckpoints(): Int {
            val count = checkpoints.size
            checkpoints.clear()
            return count
        }

        override suspend fun saveTombstone(tombstone: SyncTombstoneEntity) {
            tombstones[tombstone.tableName to tombstone.rowKey] = tombstone
        }

        override suspend fun saveTombstones(tombstones: List<SyncTombstoneEntity>) {
            tombstones.forEach { saveTombstone(it) }
        }

        override suspend fun tombstonesSince(since: Long): List<SyncTombstoneEntity> =
            tombstones.values.filter { it.deletedAt >= since }

        override suspend fun allTombstones(): List<SyncTombstoneEntity> = tombstones.values.toList()

        override suspend fun tombstone(tableName: String, rowKey: String): SyncTombstoneEntity? =
            tombstones[tableName to rowKey]

        override suspend fun deleteTombstone(tableName: String, rowKey: String): Int =
            if (tombstones.remove(tableName to rowKey) != null) 1 else 0

        override suspend fun insertConflict(conflict: SyncConflictEntity): Long {
            conflictRows += conflict
            return conflict.id
        }

        override suspend fun conflicts(): List<SyncConflictEntity> =
            conflictRows.sortedByDescending { it.detectedAt }

        override fun observeConflictCount(): Flow<Int> = flowOf(conflictRows.size)

        override suspend fun pruneConflicts(cutoff: Long): Int {
            val before = conflictRows.size
            conflictRows.removeAll { it.detectedAt < cutoff }
            return before - conflictRows.size
        }
    }

    private class FakeAuth(
        var connection: GoogleDriveConnection = GoogleDriveConnection(
            configured = true,
            connected = false,
            email = null,
            needsReauth = false,
        ),
        var connectResult: GoogleDriveConnectResult = GoogleDriveConnectResult.Cancelled,
        var intent: Intent? = null,
    ) : GoogleDriveAuth {
        var disconnectCalls = 0
        var completeCalls = 0

        override suspend fun connectionState(): GoogleDriveConnection = connection

        override fun authorizationIntent(): Intent? = intent

        override suspend fun completeAuthorization(
            resultCode: Int,
            data: Intent?,
        ): GoogleDriveConnectResult {
            completeCalls += 1
            val result = connectResult
            if (result is GoogleDriveConnectResult.Connected) {
                connection = connection.copy(
                    connected = true,
                    email = result.email,
                    needsReauth = false,
                )
            }
            return result
        }

        override suspend fun disconnect() {
            disconnectCalls += 1
            connection = connection.copy(connected = false, email = null, needsReauth = false)
        }
    }

    private class FakeEngine : GoogleDriveSyncOperations {
        var syncResult = GoogleDriveSyncReport(
            uploadedChanges = 0,
            downloadedChanges = 0,
            appliedRows = 0,
            conflictsRecorded = 0,
            fullResync = false,
            prunedRemoteChanges = 0,
            prunedConflicts = 0,
            uploadedSnapshot = false,
        )
        var backupResult = GoogleDriveBackupReport(
            fileName = "shop-yoo-backup-20261228-0200.jsonl",
            bytes = 120,
            lines = 4,
            prunedBackups = 0,
            prunedRemoteChanges = 0,
        )
        var syncError: Throwable? = null
        var backupError: Throwable? = null
        var syncCalls = 0
        var backupCalls = 0

        override suspend fun sync(): GoogleDriveSyncReport {
            syncCalls += 1
            syncError?.let { throw it }
            return syncResult
        }

        override suspend fun backup(): GoogleDriveBackupReport {
            backupCalls += 1
            backupError?.let { throw it }
            return backupResult
        }
    }

    private class RecordingScheduler : GoogleDriveWorkScheduler {
        var periodic = 0
        var debounced = 0
        var immediate = 0
        var cancelSync = 0
        val ensureBackupCalls = mutableListOf<Triple<BackupFrequency, Boolean, Boolean>>()
        val replaceBackupCalls = mutableListOf<Triple<BackupFrequency, Boolean, Boolean>>()
        val appendBackupCalls = mutableListOf<Triple<BackupFrequency, Boolean, Boolean>>()
        var cancelBackup = 0

        override fun ensurePeriodicSync() {
            periodic += 1
        }

        override fun enqueueDebouncedSync() {
            debounced += 1
        }

        override fun enqueueImmediateSync() {
            immediate += 1
        }

        override fun cancelSyncWork() {
            cancelSync += 1
        }

        override fun ensureBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
            ensureBackupCalls += Triple(frequency, wifiOnly, enabled)
        }

        override fun replaceBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
            replaceBackupCalls += Triple(frequency, wifiOnly, enabled)
        }

        override fun appendNextBackup(frequency: BackupFrequency, wifiOnly: Boolean, enabled: Boolean) {
            appendBackupCalls += Triple(frequency, wifiOnly, enabled)
        }

        override fun cancelBackup() {
            cancelBackup += 1
        }
    }

    private val now = Instant.parse("2026-12-28T07:00:00Z").toEpochMilli()
    private val clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneId.of("Asia/Makassar"))
    private val auth = FakeAuth()
    private val settings = InMemorySettings()
    private val engine = FakeEngine()
    private val syncDao = MemorySyncDao()
    private val scheduler = RecordingScheduler()

    private fun controller() = GoogleDriveBackupControllerImpl(
        auth = auth,
        settings = settings,
        engine = engine,
        syncDao = syncDao,
        deviceIds = object : DeviceIdSource {
            override suspend fun deviceId(): String = CURRENT_DEVICE
        },
        scheduler = scheduler,
        clock = clock,
    )

    private fun connect(email: String = "warung@example.com") {
        auth.connection = GoogleDriveConnection(
            configured = true,
            connected = true,
            email = email,
            needsReauth = false,
        )
    }

    @Test
    fun refreshShowsDisconnectedStateAndCurrentDevice() = runTest {
        val controller = controller()

        controller.refresh()

        val state = controller.state.value
        assertFalse(state.loading)
        assertTrue(state.configured)
        assertFalse(state.connected)
        assertNull(state.email)
        assertEquals(CURRENT_DEVICE, state.currentDeviceId)
        assertEquals(1, state.devices.size)
        assertTrue(state.devices.single().isCurrent)
        assertTrue(state.devices.single().label.isNotBlank())
    }

    @Test
    fun refreshListsRemoteDevicesAndFiltersConflictsOlderThanSixtyDays() = runTest {
        syncDao.saveCheckpoint(
            SyncCheckpointEntity(
                deviceId = CURRENT_DEVICE,
                lastSyncedAt = now - 1000,
                lastPulledAt = now - 1000,
            ),
        )
        syncDao.saveCheckpoint(
            SyncCheckpointEntity(
                deviceId = "android-remote",
                lastSeq = 3,
                lastSyncedAt = now - 5000,
                lastPulledAt = now - 5000,
            ),
        )
        syncDao.insertConflict(
            SyncConflictEntity(
                tableName = "orders",
                rowKey = "uid-1",
                localUpdatedAt = now - 100,
                remoteUpdatedAt = now - 50,
                remoteDeviceId = "android-remote",
                winner = "remote",
                detectedAt = now - 1000,
            ),
        )
        syncDao.insertConflict(
            SyncConflictEntity(
                tableName = "catalog",
                rowKey = "p-1",
                localUpdatedAt = now - 100,
                remoteUpdatedAt = now - 50,
                remoteDeviceId = "android-remote",
                winner = "local",
                detectedAt = now - GoogleDriveSyncEngine.RETENTION_MILLIS - 1,
            ),
        )
        val controller = controller()

        controller.refresh()

        val state = controller.state.value
        assertEquals(listOf(CURRENT_DEVICE, "android-remote"), state.devices.map { it.id })
        assertFalse(state.devices[1].isCurrent)
        assertEquals(listOf("orders"), state.conflicts.map { it.tableName })
    }

    @Test
    fun syncNowMapsSuccessAndPersistsTimestamp() = runTest {
        connect()
        engine.syncResult = GoogleDriveSyncReport(
            uploadedChanges = 2,
            downloadedChanges = 3,
            appliedRows = 4,
            conflictsRecorded = 1,
            fullResync = true,
            prunedRemoteChanges = 0,
            prunedConflicts = 0,
            uploadedSnapshot = false,
        )
        val controller = controller()

        val outcome = controller.syncNow()

        assertEquals(GoogleDriveSyncOutcome.Success, outcome)
        assertEquals(1, engine.syncCalls)
        assertEquals(now, settings.current.lastSyncAt)
        val state = controller.state.value
        assertFalse(state.syncing)
        assertEquals(now, state.lastSyncAt)
        assertNotNull(state.message)
        assertTrue(state.message!!.contains("2 unggah"))
        assertTrue(state.message!!.contains("3 unduh"))
        assertTrue(state.message!!.contains("1 konflik"))
        assertTrue(state.message!!.contains("sinkron ulang penuh"))
    }

    @Test
    fun syncNowDoesNothingWhenNotConnected() = runTest {
        val controller = controller()

        assertEquals(GoogleDriveSyncOutcome.NotConnected, controller.syncNow())
        assertEquals(0, engine.syncCalls)
    }

    @Test
    fun syncNowMapsFailureCategories() = runTest {
        connect()
        val controller = controller()

        engine.syncError = GoogleDriveReauthRequiredException()
        assertEquals(GoogleDriveSyncOutcome.NeedsReauth, controller.syncNow())
        assertTrue(settings.current.needsReauth)
        assertNotNull(controller.state.value.lastError)

        engine.syncError = GoogleDriveTransientException("Google sedang sibuk")
        assertEquals(GoogleDriveSyncOutcome.Retryable, controller.syncNow())
        assertEquals("Google sedang sibuk", controller.state.value.lastError)

        engine.syncError = GoogleDrivePermanentException("Akses ditolak")
        assertEquals(GoogleDriveSyncOutcome.Permanent, controller.syncNow())
        assertEquals("Akses ditolak", controller.state.value.lastError)

        engine.syncError = GoogleDriveSyncException("File sinkronisasi tidak valid")
        assertEquals(GoogleDriveSyncOutcome.Permanent, controller.syncNow())

        engine.syncError = TransferFailure("Data sedang dipakai, coba lagi")
        assertEquals(GoogleDriveSyncOutcome.Permanent, controller.syncNow())

        engine.syncError = IOException("kabel putus")
        assertEquals(GoogleDriveSyncOutcome.Retryable, controller.syncNow())
    }

    @Test
    fun backupNowMapsSuccessAndPersistsTimestamp() = runTest {
        connect()
        val controller = controller()

        val outcome = controller.backupNow()

        assertEquals(GoogleDriveSyncOutcome.Success, outcome)
        assertEquals(1, engine.backupCalls)
        assertEquals(now, settings.current.lastBackupAt)
        val state = controller.state.value
        assertFalse(state.backingUp)
        assertEquals(now, state.lastBackupAt)
        assertTrue(state.message!!.contains("shop-yoo-backup-20261228-0200.jsonl"))
    }

    @Test
    fun backupNowRetriesTransientFailure() = runTest {
        connect()
        engine.backupError = GoogleDriveTransientException("Google Drive sedang sibuk")
        val controller = controller()

        assertEquals(GoogleDriveSyncOutcome.Retryable, controller.backupNow())
        assertNull(settings.current.lastBackupAt)
        assertFalse(controller.state.value.backingUp)
        assertNotNull(controller.state.value.lastError)
    }

    @Test
    fun completeAuthorizationSchedulesWorkWhenConnected() = runTest {
        auth.connectResult = GoogleDriveConnectResult.Connected("warung@example.com")
        val controller = controller()

        val connected = controller.completeAuthorization(0, Intent())

        assertTrue(connected)
        assertEquals(1, auth.completeCalls)
        assertEquals("warung@example.com", controller.state.value.email)
        assertTrue(controller.state.value.connected)
        assertEquals(1, scheduler.periodic)
        assertEquals(1, scheduler.immediate)
        assertEquals(
            Triple(BackupFrequency.Monthly, true, true),
            scheduler.replaceBackupCalls.single(),
        )
    }

    @Test
    fun completeAuthorizationFailureAndCancelReportBack() = runTest {
        val controller = controller()
        auth.connectResult = GoogleDriveConnectResult.Cancelled
        assertFalse(controller.completeAuthorization(0, null))
        assertEquals("Login dibatalkan", controller.state.value.message)

        auth.connectResult = GoogleDriveConnectResult.Failed("Akses Google ditolak")
        assertFalse(controller.completeAuthorization(0, null))
        assertEquals("Akses Google ditolak", controller.state.value.lastError)
    }

    @Test
    fun disconnectClearsCheckpointsAndCancelsWork() = runTest {
        connect()
        syncDao.saveCheckpoint(SyncCheckpointEntity(deviceId = CURRENT_DEVICE))
        syncDao.saveCheckpoint(SyncCheckpointEntity(deviceId = "android-remote"))
        val controller = controller()

        controller.disconnectAccount()

        assertEquals(1, auth.disconnectCalls)
        assertTrue(syncDao.checkpoints.isEmpty())
        assertEquals(1, scheduler.cancelSync)
        assertEquals(1, scheduler.cancelBackup)
        assertFalse(controller.state.value.connected)
    }

    @Test
    fun backupSettingsRescheduleWorkWhenConnected() = runTest {
        connect()
        val controller = controller()

        controller.setBackupFrequency(BackupFrequency.Weekly)
        controller.setWifiOnly(false)
        controller.setBackupEnabled(false)

        assertEquals(BackupFrequency.Weekly, settings.current.backupFrequency)
        assertFalse(settings.current.wifiOnly)
        assertFalse(settings.current.backupEnabled)
        assertEquals(Triple(BackupFrequency.Weekly, true, true), scheduler.replaceBackupCalls[0])
        assertEquals(Triple(BackupFrequency.Weekly, false, true), scheduler.replaceBackupCalls[1])
        assertEquals(Triple(BackupFrequency.Weekly, false, false), scheduler.replaceBackupCalls[2])
    }

    @Test
    fun deviceLabelUpdatesCurrentDeviceWithoutTouchingSchedule() = runTest {
        connect()
        val controller = controller()

        controller.setDeviceLabel("  Kasir 1  ")

        assertEquals("Kasir 1", settings.current.deviceLabel)
        assertEquals("Kasir 1", controller.state.value.deviceLabel)
        assertEquals("Kasir 1", controller.state.value.devices.single().label)
        assertTrue(scheduler.replaceBackupCalls.isEmpty())
    }

    @Test
    fun rescheduleBackupAppendsOnlyWhenConnectedAndEnabled() = runTest {
        val controller = controller()
        controller.rescheduleBackup()
        assertTrue(scheduler.appendBackupCalls.isEmpty())

        connect()
        controller.rescheduleBackup()
        assertEquals(
            Triple(BackupFrequency.Monthly, true, true),
            scheduler.appendBackupCalls.single(),
        )

        settings.setBackupEnabled(false)
        controller.rescheduleBackup()
        assertEquals(1, scheduler.cancelBackup)
    }

    @Test
    fun onAppOpenedSchedulesConnectedWorkAndCancelsWhenDisconnected() = runTest {
        val controller = controller()
        controller.onAppOpened()
        assertEquals(1, scheduler.cancelSync)
        assertEquals(1, scheduler.cancelBackup)
        assertEquals(0, scheduler.periodic)

        connect()
        controller.onAppOpened()
        assertEquals(1, scheduler.periodic)
        assertEquals(1, scheduler.immediate)
        assertEquals(
            Triple(BackupFrequency.Monthly, true, true),
            scheduler.ensureBackupCalls.single(),
        )
    }

    @Test
    fun authorizationIntentWithoutBrowserExplainsTheProblem() {
        val controller = controller()

        assertNull(controller.authorizationIntent())
        assertNotNull(controller.state.value.lastError)

        controller.dismissMessage()
        assertNull(controller.state.value.lastError)
    }

    private companion object {
        const val CURRENT_DEVICE = "android-current"
    }
}
