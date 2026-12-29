package id.warung.monitor.feature.order.sync

import id.warung.monitor.core.database.SyncCheckpointEntity
import id.warung.monitor.core.database.SyncConflictEntity
import id.warung.monitor.core.database.SyncDao
import id.warung.monitor.core.database.SyncTombstoneEntity
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflict
import id.warung.monitor.feature.order.domain.TransferConflictWinner
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferLineError
import id.warung.monitor.feature.order.domain.TransferPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal const val DAY_MILLIS: Long = 24L * 60L * 60L * 1000L

internal enum class DriveOperation { EnsureFolder, ListFolders, ListFiles, Upload, Download, Delete }

internal class FakeDriveException(val operation: DriveOperation) :
    Exception("fake Drive failure: $operation")

/** In-memory Google Drive with one-shot fault injection for simulations. */
internal class FakeDriveClient : DriveClient {
    private var nextId = 1L
    private val items = linkedMapOf<String, Pair<DriveFile, ByteArray>>()
    private val failures = mutableMapOf<DriveOperation, Int>()

    fun failNext(operation: DriveOperation, times: Int = 1) {
        failures[operation] = (failures[operation] ?: 0) + times
    }

    fun clearFailures() {
        failures.clear()
    }

    private fun maybeFail(operation: DriveOperation) {
        val remaining = failures[operation] ?: return
        if (remaining <= 0) return
        if (remaining == 1) failures.remove(operation) else failures[operation] = remaining - 1
        throw FakeDriveException(operation)
    }

    override suspend fun ensureFolder(parentId: String, name: String): DriveFile {
        maybeFail(DriveOperation.EnsureFolder)
        listFolders(parentId).firstOrNull { it.name == name }?.let { return it }
        return createFolder(parentId, name)
    }

    override suspend fun listFolders(parentId: String): List<DriveFile> {
        maybeFail(DriveOperation.ListFolders)
        return foldersIn(parentId)
    }

    override suspend fun listFiles(parentId: String): List<DriveFile> {
        maybeFail(DriveOperation.ListFiles)
        return filesIn(parentId)
    }

    override suspend fun uploadFile(
        parentId: String,
        name: String,
        bytes: ByteArray,
        mimeType: String,
        appProperties: Map<String, String>,
    ): DriveFile {
        maybeFail(DriveOperation.Upload)
        val id = "file-${nextId++}"
        val createdAt = appProperties[GoogleDriveSyncEngine.PROP_CREATED_AT]?.toLongOrNull() ?: 0L
        val file = DriveFile(
            id = id,
            name = name,
            parentId = parentId,
            isFolder = false,
            createdAt = createdAt,
            modifiedAt = createdAt,
            size = bytes.size.toLong(),
            appProperties = appProperties,
        )
        items[id] = file to bytes.copyOf()
        return file
    }

    override suspend fun downloadFile(fileId: String): ByteArray {
        maybeFail(DriveOperation.Download)
        return bytesOf(fileId)
    }

    override suspend fun deleteFile(fileId: String) {
        maybeFail(DriveOperation.Delete)
        items.remove(fileId)
    }

    suspend fun putFile(
        parentId: String,
        name: String,
        bytes: ByteArray,
        createdAt: Long,
        extraProperties: Map<String, String> = emptyMap(),
    ): DriveFile = uploadFile(
        parentId = parentId,
        name = name,
        bytes = bytes,
        mimeType = GoogleDriveSyncEngine.MIME_JSONL,
        appProperties = mapOf(GoogleDriveSyncEngine.PROP_CREATED_AT to createdAt.toString()) +
            extraProperties,
    )

    suspend fun putFolder(parentId: String, name: String): DriveFile = createFolder(parentId, name)

    fun allFiles(): List<DriveFile> = items.values.map { it.first }.filter { !it.isFolder }

    fun foldersIn(parentId: String): List<DriveFile> =
        items.values.map { it.first }.filter { it.parentId == parentId && it.isFolder }

    fun filesIn(parentId: String): List<DriveFile> =
        items.values.map { it.first }.filter { it.parentId == parentId && !it.isFolder }

    fun folderByName(parentId: String, name: String): DriveFile? =
        foldersIn(parentId).firstOrNull { it.name == name }

    fun bytesOf(fileId: String): ByteArray =
        items[fileId]?.second?.copyOf() ?: error("missing drive file $fileId")

    fun removeFile(fileId: String) {
        items.remove(fileId)
    }

    fun backupFiles(): List<DriveFile> =
        allFiles().filter {
            it.name.startsWith(GoogleDriveSyncEngine.BACKUP_PREFIX) &&
                it.name.endsWith(GoogleDriveSyncEngine.JSONL_SUFFIX)
        }

    private fun createFolder(parentId: String, name: String): DriveFile {
        val id = "folder-${nextId++}"
        val folder = DriveFile(
            id = id,
            name = name,
            parentId = parentId,
            isFolder = true,
            createdAt = 0,
            modifiedAt = 0,
            size = 0,
        )
        items[id] = folder to ByteArray(0)
        return folder
    }
}

internal class FakeSyncDao : SyncDao {
    val checkpoints = linkedMapOf<String, SyncCheckpointEntity>()
    val tombstones = mutableListOf<SyncTombstoneEntity>()
    val conflicts = mutableListOf<SyncConflictEntity>()

    override suspend fun checkpoint(deviceId: String): SyncCheckpointEntity? = checkpoints[deviceId]

    override suspend fun allCheckpoints(): List<SyncCheckpointEntity> = checkpoints.values.toList()

    override suspend fun saveCheckpoint(checkpoint: SyncCheckpointEntity) {
        checkpoints[checkpoint.deviceId] = checkpoint
    }

    override suspend fun clearCheckpoints(): Int {
        val count = checkpoints.size
        checkpoints.clear()
        return count
    }

    override suspend fun saveTombstone(tombstone: SyncTombstoneEntity) {
        tombstones.removeAll { it.tableName == tombstone.tableName && it.rowKey == tombstone.rowKey }
        tombstones += tombstone
    }

    override suspend fun saveTombstones(tombstones: List<SyncTombstoneEntity>) {
        tombstones.forEach { saveTombstone(it) }
    }

    override suspend fun tombstonesSince(since: Long): List<SyncTombstoneEntity> =
        tombstones.filter { it.deletedAt >= since }

    override suspend fun allTombstones(): List<SyncTombstoneEntity> = tombstones.toList()

    override suspend fun tombstone(tableName: String, rowKey: String): SyncTombstoneEntity? =
        tombstones.firstOrNull { it.tableName == tableName && it.rowKey == rowKey }

    override suspend fun deleteTombstone(tableName: String, rowKey: String): Int {
        val before = tombstones.size
        tombstones.removeAll { it.tableName == tableName && it.rowKey == rowKey }
        return before - tombstones.size
    }

    override suspend fun insertConflict(conflict: SyncConflictEntity): Long {
        val id = conflicts.size + 1L
        conflicts += conflict.copy(id = id)
        return id
    }

    override suspend fun conflicts(): List<SyncConflictEntity> = conflicts.reversed()

    override fun observeConflictCount(): Flow<Int> = flowOf(conflicts.size)

    override suspend fun pruneConflicts(cutoff: Long): Int {
        val before = conflicts.size
        conflicts.removeAll { it.detectedAt < cutoff }
        return before - conflicts.size
    }
}

/** One row in the fake per-device database, modeled on Rust's LWW fields. */
internal data class FakeRow(
    val table: String,
    val key: String,
    val value: String,
    val updatedAt: Long,
    val deviceId: String,
    val deleted: Boolean = false,
) {
    val version: Pair<Long, String> get() = updatedAt to deviceId
}

internal class FakeDeviceDb {
    private val rows = linkedMapOf<String, FakeRow>()

    fun write(table: String, key: String, value: String, updatedAt: Long, deviceId: String) {
        rows["$table/$key"] = FakeRow(table, key, value, updatedAt, deviceId, deleted = false)
    }

    fun delete(table: String, key: String, deletedAt: Long, deviceId: String) {
        rows["$table/$key"] = FakeRow(table, key, "", deletedAt, deviceId, deleted = true)
    }

    fun read(table: String, key: String): FakeRow? = rows["$table/$key"]

    fun snapshot(): Map<String, FakeRow> = rows.toMap()

    fun exportLines(deviceId: String, since: Long): List<FakeRow> =
        rows.values
            .filter { it.updatedAt >= since }
            .filter { since == 0L || it.deviceId.isEmpty() || it.deviceId == deviceId }
            .sortedBy { it.updatedAt }

    fun apply(remote: FakeRow): Pair<String, TransferConflictWinner?> {
        val key = "${remote.table}/${remote.key}"
        val local = rows[key]
        if (local == null) {
            rows[key] = remote
            return "insert" to null
        }
        if (local.version == remote.version) return "skip" to null
        val remoteWins = remote.updatedAt > local.updatedAt ||
            (remote.updatedAt == local.updatedAt && remote.deviceId > local.deviceId)
        val winner = if (remoteWins) TransferConflictWinner.Remote else TransferConflictWinner.Local
        if (remoteWins) rows[key] = remote
        return (if (remoteWins) "update" else "skip") to winner
    }

    private fun encode(row: FakeRow): String =
        listOf(
            row.table,
            row.key,
            row.updatedAt.toString(),
            row.deviceId,
            if (row.deleted) "1" else "0",
            row.value,
        ).joinToString("\t")

    fun encode(rows: List<FakeRow>): ByteArray {
        if (rows.isEmpty()) return ByteArray(0)
        return (rows.joinToString("\n") { encode(it) } + "\n").encodeToByteArray()
    }

    fun decode(bytes: ByteArray): List<FakeRow> {
        if (bytes.isEmpty()) return emptyList()
        return bytes.decodeToString().trimEnd('\n').split('\n').map { line ->
            val parts = line.split('\t', limit = 6)
            FakeRow(
                table = parts[0],
                key = parts[1],
                value = parts[5],
                updatedAt = parts[2].toLong(),
                deviceId = parts[3],
                deleted = parts[4] == "1",
            )
        }
    }
}

/**
 * Transfer gateway double that mirrors Rust's LWW decisions on [FakeDeviceDb].
 *
 * [CORRUPT_MARKER] lets a simulation upload a file Rust would reject, without
 * making the rest of the file format unparseable.
 */
internal class FakeTransferGateway(
    private val db: FakeDeviceDb,
    private val sync: FakeSyncDao,
) : SyncTransferGateway {
    override suspend fun exportChanges(request: TransferChangeExportRequest): SyncExport {
        val rows = db.exportLines(request.deviceId, request.sinceMillis)
        val bytes = db.encode(rows)
        return SyncExport(
            bytes = bytes,
            result = TransferExportResult(
                bytes = bytes.size.toLong(),
                lines = GoogleDriveSyncEngine.EMPTY_CHANGE_LINES + rows.size,
                orders = rows.count { it.table == "orders" },
                sha256 = "",
            ),
        )
    }

    override suspend fun applyChanges(bytes: ByteArray): TransferPreview {
        if (isCorrupt(bytes)) {
            return TransferPreview(
                counts = TransferCounts(error = 1),
                orders = 0,
                items = 0,
                catalog = 0,
                paymentMethods = 0,
                hasStore = false,
                errors = listOf(TransferLineError(line = 1, reason = "baris rusak")),
                errorsTruncated = false,
                version = 2,
                dbSchema = 18,
                appVersion = "test",
                exportedAt = "",
            )
        }
        var insert = 0
        var update = 0
        var skip = 0
        val conflicts = mutableListOf<TransferConflict>()
        for (row in db.decode(bytes)) {
            val localBefore = db.read(row.table, row.key)
            val (outcome, winner) = db.apply(row)
            when (outcome) {
                "insert" -> insert++
                "update" -> update++
                else -> skip++
            }
            if (winner != null) {
                conflicts += TransferConflict(
                    table = row.table,
                    rowKey = row.key,
                    localUpdatedAt = localBefore?.updatedAt ?: 0L,
                    remoteUpdatedAt = row.updatedAt,
                    remoteDeviceId = row.deviceId,
                    winner = winner,
                )
            }
            if (row.deleted) {
                sync.saveTombstone(
                    SyncTombstoneEntity(row.table, row.key, row.updatedAt, row.deviceId),
                )
            } else {
                sync.deleteTombstone(row.table, row.key)
            }
        }
        return TransferPreview(
            counts = TransferCounts(insert = insert, update = update, skip = skip),
            orders = 0,
            items = 0,
            catalog = 0,
            paymentMethods = 0,
            hasStore = false,
            errors = emptyList(),
            errorsTruncated = false,
            version = 2,
            dbSchema = 18,
            appVersion = "test",
            exportedAt = "",
            conflicts = conflicts,
        )
    }

    private fun isCorrupt(bytes: ByteArray): Boolean =
        bytes.size >= CORRUPT_MARKER.size &&
            CORRUPT_MARKER.indices.all { bytes[it] == CORRUPT_MARKER[it] }

    companion object {
        val CORRUPT_MARKER: ByteArray = "CORRUPT-ROW\n".encodeToByteArray()
    }
}

internal class Device(
    val id: String,
    val drive: FakeDriveClient,
    val sync: FakeSyncDao = FakeSyncDao(),
    val db: FakeDeviceDb = FakeDeviceDb(),
    var clock: Long = 1_000_000L,
    val retentionMillis: Long = GoogleDriveSyncEngine.RETENTION_MILLIS,
    val maxBackups: Int = GoogleDriveSyncEngine.MAX_BACKUPS,
) {
    val engine = GoogleDriveSyncEngine(
        drive = drive,
        transfer = FakeTransferGateway(db, sync),
        sync = sync,
        dbPath = "unused",
        deviceId = { id },
        appVersion = "test",
        now = { clock },
        retentionMillis = retentionMillis,
        maxBackups = maxBackups,
    )
}

internal fun twoDevices(): Pair<Device, Device> {
    val drive = FakeDriveClient()
    return Device("android-a", drive) to Device("android-b", drive)
}

/** Independent LWW oracle: the newest `(updatedAt, deviceId)` ever written. */
internal class ReferenceModel {
    private val rows = linkedMapOf<String, FakeRow>()

    fun write(table: String, key: String, value: String, updatedAt: Long, deviceId: String) {
        upsert(FakeRow(table, key, value, updatedAt, deviceId, deleted = false))
    }

    fun delete(table: String, key: String, deletedAt: Long, deviceId: String) {
        upsert(FakeRow(table, key, "", deletedAt, deviceId, deleted = true))
    }

    fun row(table: String, key: String): FakeRow? = rows["$table/$key"]

    fun rows(): Map<String, FakeRow> = rows.toMap()

    fun apply(row: FakeRow) {
        upsert(row)
    }

    fun keysFor(table: String): List<String> =
        rows.values.filter { it.table == table }.map { it.key }.sorted()

    private fun upsert(candidate: FakeRow) {
        val composite = "${candidate.table}/${candidate.key}"
        val current = rows[composite]
        val wins = current == null ||
            candidate.updatedAt > current.updatedAt ||
            (candidate.updatedAt == current.updatedAt && candidate.deviceId > current.deviceId)
        if (wins) rows[composite] = candidate
    }
}
