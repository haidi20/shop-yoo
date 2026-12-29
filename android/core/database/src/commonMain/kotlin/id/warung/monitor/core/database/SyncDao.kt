package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Seam repositories use to record local deletes without depending on Room. */
interface SyncTombstoneRecorder {
    suspend fun record(tableName: String, rowKey: String, deletedAt: Long, deviceId: String = "")

    suspend fun lastDeletedAt(tableName: String, rowKey: String): Long = 0L
}

/**
 * Keeps a local LWW version strictly newer than the row or tombstone it
 * replaces, even when two edits happen in the same wall-clock millisecond.
 */
fun nextSyncTimestamp(now: Long, existing: Long): Long =
    if (now <= existing) existing + 1 else now

/**
 * Same guarantee as [nextSyncTimestamp], also accounting for an existing
 * tombstone so re-creating a row with the same key cannot lose to its delete.
 */
suspend fun nextSyncTimestamp(
    now: Long,
    existing: Long,
    tombstones: SyncTombstoneRecorder?,
    tableName: String,
    rowKey: String,
): Long = nextSyncTimestamp(
    now = now,
    existing = maxOf(existing, tombstones?.lastDeletedAt(tableName, rowKey) ?: 0L),
)

/** Room-backed tombstone writer; the sync engine maps empty device ids to this device. */
class RoomSyncTombstoneRecorder(private val dao: SyncDao) : SyncTombstoneRecorder {
    override suspend fun lastDeletedAt(tableName: String, rowKey: String): Long =
        dao.tombstone(tableName, rowKey)?.deletedAt ?: 0L

    override suspend fun record(tableName: String, rowKey: String, deletedAt: Long, deviceId: String) {
        val existing = lastDeletedAt(tableName, rowKey)
        dao.saveTombstone(
            SyncTombstoneEntity(
                tableName = tableName,
                rowKey = rowKey,
                deletedAt = nextSyncTimestamp(deletedAt, existing),
                deviceId = deviceId,
            ),
        )
    }
}

/** Reads and writes the sync bookkeeping tables. */
@Dao
interface SyncDao {

    @Query("SELECT * FROM sync_checkpoints WHERE device_id = :deviceId")
    suspend fun checkpoint(deviceId: String): SyncCheckpointEntity?

    @Query("SELECT * FROM sync_checkpoints ORDER BY device_id")
    suspend fun allCheckpoints(): List<SyncCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCheckpoint(checkpoint: SyncCheckpointEntity)

    @Query("DELETE FROM sync_checkpoints")
    suspend fun clearCheckpoints(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveTombstone(tombstone: SyncTombstoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveTombstones(tombstones: List<SyncTombstoneEntity>)

    @Query("SELECT * FROM sync_tombstones WHERE deleted_at >= :since ORDER BY deleted_at, table_name, row_key")
    suspend fun tombstonesSince(since: Long): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstones ORDER BY table_name, row_key")
    suspend fun allTombstones(): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstones WHERE table_name = :tableName AND row_key = :rowKey")
    suspend fun tombstone(tableName: String, rowKey: String): SyncTombstoneEntity?

    @Query("DELETE FROM sync_tombstones WHERE table_name = :tableName AND row_key = :rowKey")
    suspend fun deleteTombstone(tableName: String, rowKey: String): Int

    @Insert
    suspend fun insertConflict(conflict: SyncConflictEntity): Long

    @Query("SELECT * FROM sync_conflicts ORDER BY detected_at DESC, id DESC")
    suspend fun conflicts(): List<SyncConflictEntity>

    @Query("SELECT COUNT(*) FROM sync_conflicts")
    fun observeConflictCount(): Flow<Int>

    @Query("DELETE FROM sync_conflicts WHERE detected_at < :cutoff")
    suspend fun pruneConflicts(cutoff: Long): Int
}
