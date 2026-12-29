package id.warung.monitor.feature.order.sync

import id.warung.monitor.core.database.SyncCheckpointEntity
import id.warung.monitor.core.database.SyncConflictEntity
import id.warung.monitor.core.database.SyncDao
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferPreview
import kotlin.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One incremental sync run, used by the UI summary and tests. */
data class GoogleDriveSyncReport(
    val uploadedChanges: Int,
    val downloadedChanges: Int,
    val appliedRows: Int,
    val conflictsRecorded: Int,
    val fullResync: Boolean,
    val prunedRemoteChanges: Int,
    val prunedConflicts: Int,
    val uploadedSnapshot: Boolean,
)

/** One backup snapshot run. */
data class GoogleDriveBackupReport(
    val fileName: String,
    val bytes: Long,
    val lines: Int,
    val prunedBackups: Int,
    val prunedRemoteChanges: Int,
)

/** A sync file the app cannot safely apply (corrupt or unsupported). */
class GoogleDriveSyncException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Narrow seam for the Android controller and its unit tests. */
interface GoogleDriveSyncOperations {
    suspend fun sync(): GoogleDriveSyncReport

    suspend fun backup(): GoogleDriveBackupReport
}

/**
 * Two-way, offline-first Google Drive sync backed by the Rust transfer engine.
 *
 * Layout (fixed, no folder picker):
 * - `ShopYoo/Sync/<device_id>/<seq>.jsonl` for incremental changes;
 * - `ShopYoo/Backup/shop-yoo-backup-YYYYMMDD-HHmm.jsonl` for snapshots.
 *
 * Rules from `docs/backup-google-drive-plan.md`:
 * - push local changes before pulling, so a stale device never loses its edits;
 * - LWW is decided by Rust using `(updated_at, device_id)`, tombstones included;
 * - change files and local conflict rows older than 60 days are pruned only
 *   after a snapshot exists; tombstones are never pruned;
 * - a device offline for more than 60 days restores the newest snapshot, applies
 *   the remaining change files and resets the remote watermarks;
 * - the newest [maxBackups] snapshots are kept, and a snapshot is written even
 *   when the scheduled backup toggle is off if a stale device has no snapshot.
 */
class GoogleDriveSyncEngine(
    private val drive: DriveClient,
    private val transfer: SyncTransferGateway,
    private val sync: SyncDao,
    private val dbPath: String,
    private val deviceId: suspend () -> String,
    private val appVersion: String = "",
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val retentionMillis: Long = RETENTION_MILLIS,
    private val maxBackups: Int = MAX_BACKUPS,
) : GoogleDriveSyncOperations {
    private val mutex = Mutex()

    override suspend fun sync(): GoogleDriveSyncReport = mutex.withLock {
        val startedAt = now()
        val me = deviceId()
        val folders = ensureFolders()
        val ownFolder = drive.ensureFolder(folders.sync.id, me)
        var own = sync.checkpoint(me) ?: SyncCheckpointEntity(deviceId = me)
        var uploaded = 0
        var downloaded = 0
        var appliedRows = 0
        var conflicts = 0
        var fullResync = false
        var uploadedSnapshot = false

        // 1. Push local first. A device that has been offline for weeks must
        //    publish its own edits before the snapshot restore can touch them.
        val exportCutoff = startedAt
        val exported = transfer.exportChanges(
            TransferChangeExportRequest(
                dbPath = dbPath,
                deviceId = me,
                sinceMillis = own.lastUploadedAt,
                appVersion = appVersion,
                nowMillis = exportCutoff,
                includeLogo = false,
                includeCameraConfig = false,
            ),
        )
        if (exported.result.lines > EMPTY_CHANGE_LINES) {
            val seq = own.lastSeq + 1
            drive.uploadFile(
                parentId = ownFolder.id,
                name = "$seq.jsonl",
                bytes = exported.bytes,
                mimeType = MIME_JSONL,
                appProperties = changeProperties(me, seq, exportCutoff),
            )
            own = own.copy(lastSeq = seq, lastUploadedAt = exportCutoff)
            uploaded = 1
        } else if (own.lastUploadedAt < exportCutoff) {
            // The empty export still proves every row before this instant was
            // read. The query uses `>=`, so a same-millisecond write is safe.
            own = own.copy(lastUploadedAt = exportCutoff)
        }
        sync.saveCheckpoint(own)

        // 2. A fresh device has no change-file history to pull, and a device
        //    that has not synced for more than the retention window may have
        //    missed pruned change files. Restore the latest snapshot for both.
        val lastSyncReference = maxOf(own.lastSyncedAt, own.lastPulledAt)
        val stale = lastSyncReference > 0 && startedAt - lastSyncReference > retentionMillis
        var backups = listBackups(folders.backup.id)
        val latestBackup = backups.firstOrNull()
        if (latestBackup != null && (lastSyncReference == 0L || stale)) {
            fullResync = true
            val preview = applyChangeFile(drive.downloadFile(latestBackup.id), startedAt)
            appliedRows += preview.counts.insert + preview.counts.update
            conflicts += preview.conflicts.size
        } else if (stale) {
            fullResync = true
        }

        // 3. Pull every remote device's files in seq order.
        val remoteFolders = drive.listFolders(folders.sync.id)
            .filter { it.id != ownFolder.id && it.name != me }
            .sortedBy { it.name }
        for (folder in remoteFolders) {
            val remoteDevice = folder.name
            val files = drive.listFiles(folder.id)
                .mapNotNull { file -> parseSeq(file.name)?.let { seq -> seq to file } }
                .sortedBy { it.first }
            if (files.isEmpty()) continue
            var checkpoint = sync.checkpoint(remoteDevice)
                ?: SyncCheckpointEntity(deviceId = remoteDevice)
            for ((seq, file) in files) {
                if (seq <= checkpoint.lastSeq) continue
                val preview = applyChangeFile(drive.downloadFile(file.id), startedAt)
                appliedRows += preview.counts.insert + preview.counts.update
                conflicts += preview.conflicts.size
                checkpoint = checkpoint.copy(
                    lastSeq = seq,
                    lastPulledAt = startedAt,
                    lastSyncedAt = startedAt,
                )
                sync.saveCheckpoint(checkpoint)
                downloaded += 1
            }
            if (stale) {
                // The snapshot already contains the older state; mark every
                // remaining seq present so it is never downloaded twice.
                val newestSeq = files.last().first
                if (newestSeq > checkpoint.lastSeq) {
                    checkpoint = checkpoint.copy(
                        lastSeq = newestSeq,
                        lastPulledAt = startedAt,
                        lastSyncedAt = startedAt,
                    )
                    sync.saveCheckpoint(checkpoint)
                }
            }
        }

        // 4. A stale device with no snapshot leaves one behind so the next
        //    stale device can recover even when the backup toggle is off.
        backups = listBackups(folders.backup.id)
        if (stale && backups.isEmpty()) {
            uploadSnapshot(folders, me, startedAt)
            uploadedSnapshot = true
            backups = listBackups(folders.backup.id)
        }

        // 5. Prune only after a snapshot exists; tombstones stay untouched.
        val prunedRemote = if (backups.isNotEmpty()) {
            pruneRemoteChanges(folders.sync.id, startedAt)
        } else {
            0
        }
        val prunedConflicts = sync.pruneConflicts(startedAt - retentionMillis)

        own = sync.checkpoint(me) ?: own
        sync.saveCheckpoint(own.copy(lastSyncedAt = startedAt, lastPulledAt = startedAt))

        GoogleDriveSyncReport(
            uploadedChanges = uploaded,
            downloadedChanges = downloaded,
            appliedRows = appliedRows,
            conflictsRecorded = conflicts,
            fullResync = fullResync,
            prunedRemoteChanges = prunedRemote,
            prunedConflicts = prunedConflicts,
            uploadedSnapshot = uploadedSnapshot,
        )
    }

    override suspend fun backup(): GoogleDriveBackupReport = mutex.withLock {
        val startedAt = now()
        val me = deviceId()
        val folders = ensureFolders()
        val snapshot = uploadSnapshot(folders, me, startedAt)
        val backups = listBackups(folders.backup.id)
        val staleBackups = backups.drop(maxBackups.coerceAtLeast(1))
        for (file in staleBackups) {
            drive.deleteFile(file.id)
        }
        val prunedRemote = pruneRemoteChanges(folders.sync.id, startedAt)
        sync.pruneConflicts(startedAt - retentionMillis)
        GoogleDriveBackupReport(
            fileName = snapshot.name,
            bytes = snapshot.bytes,
            lines = snapshot.lines,
            prunedBackups = staleBackups.size,
            prunedRemoteChanges = prunedRemote,
        )
    }

    private suspend fun ensureFolders(): Folders {
        val root = drive.ensureFolder(ROOT_ID, ROOT_FOLDER)
        val syncFolder = drive.ensureFolder(root.id, SYNC_FOLDER)
        val backupFolder = drive.ensureFolder(root.id, BACKUP_FOLDER)
        return Folders(sync = syncFolder, backup = backupFolder)
    }

    private suspend fun uploadSnapshot(
        folders: Folders,
        me: String,
        startedAt: Long,
    ): SnapshotInfo {
        val exported = transfer.exportChanges(
            TransferChangeExportRequest(
                dbPath = dbPath,
                deviceId = me,
                sinceMillis = 0,
                appVersion = appVersion,
                nowMillis = startedAt,
                includeLogo = true,
                includeCameraConfig = true,
            ),
        )
        val name = backupFileName(startedAt)
        drive.uploadFile(
            parentId = folders.backup.id,
            name = name,
            bytes = exported.bytes,
            mimeType = MIME_JSONL,
            appProperties = mapOf(
                PROP_KIND to KIND_BACKUP,
                PROP_DEVICE_ID to me,
                PROP_CREATED_AT to startedAt.toString(),
            ),
        )
        return SnapshotInfo(
            name = name,
            bytes = exported.result.bytes,
            lines = exported.result.lines,
        )
    }

    private suspend fun applyChangeFile(bytes: ByteArray, detectedAt: Long): TransferPreview {
        val preview = transfer.applyChanges(bytes)
        if (preview.errors.isNotEmpty() || preview.counts.error > 0) {
            val reason = preview.errors.firstOrNull()?.reason ?: "baris tidak valid"
            throw GoogleDriveSyncException("File sinkronisasi tidak valid: $reason")
        }
        for (conflict in preview.conflicts) {
            sync.insertConflict(
                SyncConflictEntity(
                    tableName = conflict.table,
                    rowKey = conflict.rowKey,
                    localUpdatedAt = conflict.localUpdatedAt,
                    remoteUpdatedAt = conflict.remoteUpdatedAt,
                    remoteDeviceId = conflict.remoteDeviceId,
                    winner = conflict.winner.name.lowercase(),
                    detectedAt = detectedAt,
                ),
            )
        }
        return preview
    }

    private suspend fun listBackups(backupFolderId: String): List<DriveFile> =
        drive.listFiles(backupFolderId)
            .filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(JSONL_SUFFIX) }
            .sortedWith(
                compareByDescending<DriveFile> { it.createdAt.takeIf { at -> at > 0 } ?: it.modifiedAt }
                    .thenByDescending { it.name },
            )

    private suspend fun pruneRemoteChanges(syncFolderId: String, startedAt: Long): Int {
        val cutoff = startedAt - retentionMillis
        var deleted = 0
        for (folder in drive.listFolders(syncFolderId)) {
            for (file in drive.listFiles(folder.id)) {
                if (parseSeq(file.name) == null) continue
                val created = file.createdAt.takeIf { it > 0 } ?: continue
                if (created < cutoff) {
                    drive.deleteFile(file.id)
                    deleted += 1
                }
            }
        }
        return deleted
    }

    private fun changeProperties(me: String, seq: Long, createdAt: Long): Map<String, String> =
        mapOf(
            PROP_KIND to KIND_CHANGE,
            PROP_DEVICE_ID to me,
            PROP_SEQ to seq.toString(),
            PROP_CREATED_AT to createdAt.toString(),
        )

    private data class Folders(val sync: DriveFile, val backup: DriveFile)

    private data class SnapshotInfo(val name: String, val bytes: Long, val lines: Int)

    companion object {
        const val ROOT_ID: String = "root"
        const val ROOT_FOLDER: String = "ShopYoo"
        const val SYNC_FOLDER: String = "Sync"
        const val BACKUP_FOLDER: String = "Backup"
        const val MIME_JSONL: String = "application/json"
        const val JSONL_SUFFIX: String = ".jsonl"
        const val BACKUP_PREFIX: String = "shop-yoo-backup-"
        const val RETENTION_DAYS: Int = 60
        const val RETENTION_MILLIS: Long = RETENTION_DAYS * 24L * 60L * 60L * 1000L
        const val MAX_BACKUPS: Int = 12

        /** Meta + footer only: an incremental export with no data changes. */
        const val EMPTY_CHANGE_LINES: Int = 2

        const val PROP_KIND: String = "kind"
        const val PROP_DEVICE_ID: String = "deviceId"
        const val PROP_SEQ: String = "seq"
        const val PROP_CREATED_AT: String = "createdAt"
        const val KIND_CHANGE: String = "change"
        const val KIND_BACKUP: String = "backup"

        internal fun parseSeq(name: String): Long? =
            name.removeSuffix(JSONL_SUFFIX)
                .takeIf { name.endsWith(JSONL_SUFFIX) }
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
    }
}
