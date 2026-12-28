package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Records a row deletion so other devices never resurrect the deleted row.
 *
 * `table_name` uses the sync table names (`orders`, `catalog`,
 * `payment_methods`, `store`). Tombstones are intentionally never pruned by
 * the 60-day change retention; they ride along in backup snapshots.
 */
@Entity(
    tableName = "sync_tombstones",
    primaryKeys = ["table_name", "row_key"],
)
data class SyncTombstoneEntity(
    @ColumnInfo(name = "table_name")
    val tableName: String,
    @ColumnInfo(name = "row_key")
    val rowKey: String,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long,
    @ColumnInfo(name = "device_id", defaultValue = "''")
    val deviceId: String = "",
)

/**
 * Per-device watermark for incremental sync.
 *
 * One row exists for the local device (upload cursor) and one for every
 * remote device whose change files have been applied.
 */
@Entity(tableName = "sync_checkpoints")
data class SyncCheckpointEntity(
    @PrimaryKey
    @ColumnInfo(name = "device_id")
    val deviceId: String,
    @ColumnInfo(name = "last_seq")
    val lastSeq: Long = 0,
    @ColumnInfo(name = "last_synced_at")
    val lastSyncedAt: Long = 0,
    @ColumnInfo(name = "last_pulled_at")
    val lastPulledAt: Long = 0,
    @ColumnInfo(name = "last_uploaded_at")
    val lastUploadedAt: Long = 0,
)

/** One resolved LWW conflict kept for the 60-day local conflict log. */
@Entity(
    tableName = "sync_conflicts",
    indices = [Index(value = ["detected_at"], name = "index_sync_conflicts_detected_at")],
)
data class SyncConflictEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "table_name")
    val tableName: String,
    @ColumnInfo(name = "row_key")
    val rowKey: String,
    @ColumnInfo(name = "local_updated_at")
    val localUpdatedAt: Long,
    @ColumnInfo(name = "remote_updated_at")
    val remoteUpdatedAt: Long,
    @ColumnInfo(name = "remote_device_id")
    val remoteDeviceId: String,
    @ColumnInfo(name = "winner")
    val winner: String,
    @ColumnInfo(name = "detected_at")
    val detectedAt: Long,
)
