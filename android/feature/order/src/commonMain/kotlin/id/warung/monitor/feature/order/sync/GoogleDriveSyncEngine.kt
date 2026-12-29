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
 * - a backup also pushes local changes, so active devices pull them incrementally;
 * - LWW is decided by Rust using `(updated_at, device_id)`, tombstones included;
 * - change files and local conflict rows older than 60 days are pruned only
 *   after a complete snapshot exists; tombstones are never pruned;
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
        val convergence = convergeLocked(
            startedAt = startedAt,
            me = me,
            folders = folders,
            ownFolder = ownFolder,
            uploadSnapshotWhenMissing = true,
        )

        // 5. Expired change files are pruned only after a complete snapshot
        //    exported from this converged device. An older snapshot may not
        //    contain a change file uploaded after it, so refresh it first.
        val expired = expiredRemoteChanges(folders.sync.id, startedAt)
        var backups = listBackups(folders.backup.id)
        var uploadedSnapshot = convergence.uploadedSnapshot
        if (backups.isNotEmpty() && expired.isNotEmpty() && !uploadedSnapshot) {
            uploadSnapshot(folders, me, startedAt)
            rotateBackups(folders.backup.id)
            uploadedSnapshot = true
            backups = listBackups(folders.backup.id)
        }
        val prunedRemote = if (backups.firstOrNull()?.isCompleteSnapshot() == true) {
            deleteFiles(expired)
        } else {
            0
        }
        val prunedConflicts = sync.pruneConflicts(startedAt - retentionMillis)

        GoogleDriveSyncReport(
            uploadedChanges = convergence.uploadedChanges,
            downloadedChanges = convergence.downloadedChanges,
            appliedRows = convergence.appliedRows,
            conflictsRecorded = convergence.conflicts,
            fullResync = convergence.fullResync,
            prunedRemoteChanges = prunedRemote,
            prunedConflicts = prunedConflicts,
            uploadedSnapshot = uploadedSnapshot,
        )
    }

    /**
     * Push, optionally restore a snapshot, then pull every remote change file.
     *
     * Both sync and backup use this path so a snapshot is always exported from
     * a database that has already converged with every available remote file.
     * That makes it safe to prune expired change files after the snapshot.
     */
    private suspend fun convergeLocked(
        startedAt: Long,
        me: String,
        folders: Folders,
        ownFolder: DriveFile,
        uploadSnapshotWhenMissing: Boolean,
    ): Convergence {
        var downloaded = 0
        var appliedRows = 0
        var conflicts = 0
        var fullResync = false
        var uploadedSnapshot = false

        // 1. Push local first. A device that has been offline for weeks must
        //    publish its own edits before the snapshot restore can touch them.
        val uploaded = pushLocalChanges(ownFolder, me, startedAt)
        var own = sync.checkpoint(me) ?: SyncCheckpointEntity(deviceId = me)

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
        if (stale && backups.isEmpty() && uploadSnapshotWhenMissing) {
            uploadSnapshot(folders, me, startedAt)
            uploadedSnapshot = true
        }

        own = sync.checkpoint(me) ?: own
        sync.saveCheckpoint(own.copy(lastSyncedAt = startedAt, lastPulledAt = startedAt))

        return Convergence(
            uploadedChanges = uploaded,
            downloadedChanges = downloaded,
            appliedRows = appliedRows,
            conflicts = conflicts,
            fullResync = fullResync,
            uploadedSnapshot = uploadedSnapshot,
        )
    }

    override suspend fun backup(): GoogleDriveBackupReport = mutex.withLock {
        val startedAt = now()
        val me = deviceId()
        val folders = ensureFolders()
        val ownFolder = drive.ensureFolder(folders.sync.id, me)
        // A backup must represent the whole account, not only this device's
        // current database. Converge first, then upload a complete snapshot.
        convergeLocked(
            startedAt = startedAt,
            me = me,
            folders = folders,
            ownFolder = ownFolder,
            uploadSnapshotWhenMissing = false,
        )
        val snapshot = uploadSnapshot(folders, me, startedAt)
        val prunedBackups = rotateBackups(folders.backup.id)
        val prunedRemote = pruneRemoteChanges(folders.sync.id, startedAt)
        sync.pruneConflicts(startedAt - retentionMillis)
        GoogleDriveBackupReport(
            fileName = snapshot.name,
            bytes = snapshot.bytes,
            lines = snapshot.lines,
            prunedBackups = prunedBackups,
            prunedRemoteChanges = prunedRemote,
        )
    }

    /** Pushes local changes to `ShopYoo/Sync/<me>` and advances the upload checkpoint. */
    private suspend fun pushLocalChanges(
        ownFolder: DriveFile,
        me: String,
        startedAt: Long,
    ): Int {
        var own = sync.checkpoint(me) ?: SyncCheckpointEntity(deviceId = me)
        val exported = transfer.exportChanges(
            TransferChangeExportRequest(
                dbPath = dbPath,
                deviceId = me,
                sinceMillis = own.lastUploadedAt,
                appVersion = appVersion,
                nowMillis = startedAt,
                includeLogo = false,
                includeCameraConfig = false,
            ),
        )
        var uploaded = 0
        if (exported.result.lines > EMPTY_CHANGE_LINES) {
            val seq = own.lastSeq + 1
            drive.uploadFile(
                parentId = ownFolder.id,
                name = "$seq.jsonl",
                bytes = exported.bytes,
                mimeType = MIME_JSONL,
                appProperties = changeProperties(me, seq, startedAt),
            )
            own = own.copy(lastSeq = seq, lastUploadedAt = startedAt)
            uploaded = 1
        } else if (own.lastUploadedAt < startedAt) {
            // The empty export still proves every row before this instant was
            // read. The query uses `>=`, so a same-millisecond write is safe.
            own = own.copy(lastUploadedAt = startedAt)
        }
        sync.saveCheckpoint(own)
        return uploaded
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
                PROP_COMPLETE to "true",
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

    private suspend fun expiredRemoteChanges(
        syncFolderId: String,
        startedAt: Long,
    ): List<DriveFile> {
        val cutoff = startedAt - retentionMillis
        val expired = mutableListOf<DriveFile>()
        for (folder in drive.listFolders(syncFolderId)) {
            for (file in drive.listFiles(folder.id)) {
                if (parseSeq(file.name) == null) continue
                val created = file.createdAt.takeIf { it > 0 } ?: continue
                if (created < cutoff) {
                    expired += file
                }
            }
        }
        return expired
    }

    private suspend fun pruneRemoteChanges(syncFolderId: String, startedAt: Long): Int =
        deleteFiles(expiredRemoteChanges(syncFolderId, startedAt))

    private suspend fun deleteFiles(files: List<DriveFile>): Int {
        for (file in files) {
            drive.deleteFile(file.id)
        }
        return files.size
    }

    private suspend fun rotateBackups(backupFolderId: String): Int {
        val backups = listBackups(backupFolderId)
        val staleBackups = backups.drop(maxBackups.coerceAtLeast(1))
        return deleteFiles(staleBackups)
    }

    private fun changeProperties(me: String, seq: Long, createdAt: Long): Map<String, String> =
        mapOf(
            PROP_KIND to KIND_CHANGE,
            PROP_DEVICE_ID to me,
            PROP_SEQ to seq.toString(),
            PROP_CREATED_AT to createdAt.toString(),
        )

    private fun DriveFile.isCompleteSnapshot(): Boolean =
        name.startsWith(BACKUP_PREFIX) &&
            name.endsWith(JSONL_SUFFIX) &&
            appProperties[PROP_COMPLETE] == "true"

    private data class Convergence(
        val uploadedChanges: Int,
        val downloadedChanges: Int,
        val appliedRows: Int,
        val conflicts: Int,
        val fullResync: Boolean,
        val uploadedSnapshot: Boolean,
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
        const val PROP_COMPLETE: String = "complete"
        const val KIND_CHANGE: String = "change"
        const val KIND_BACKUP: String = "backup"

        internal fun parseSeq(name: String): Long? =
            name.removeSuffix(JSONL_SUFFIX)
                .takeIf { name.endsWith(JSONL_SUFFIX) }
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
    }
}
