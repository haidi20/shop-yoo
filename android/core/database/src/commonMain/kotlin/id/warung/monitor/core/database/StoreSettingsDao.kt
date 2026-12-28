package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Full CRUD for the single [StoreSettingsEntity] row. */
@Dao
interface StoreSettingsDao {

    @Query("SELECT * FROM store_settings WHERE id = ${StoreSettingsEntity.SINGLETON_ID}")
    suspend fun settings(): StoreSettingsEntity?

    @Query(
        "SELECT * FROM store_settings WHERE id = ${StoreSettingsEntity.SINGLETON_ID} " +
            "AND updated_at >= :since",
    )
    suspend fun syncChangeSince(since: Long): StoreSettingsEntity?

    @Query(
        "UPDATE store_settings SET updated_by = :deviceId " +
            "WHERE id = ${StoreSettingsEntity.SINGLETON_ID}",
    )
    suspend fun setUpdatedBy(deviceId: String): Int

    @Query("SELECT * FROM store_settings WHERE id = ${StoreSettingsEntity.SINGLETON_ID}")
    fun observe(): Flow<StoreSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(row: StoreSettingsEntity)

    /** Deletes the row; the app then falls back to its default store identity. */
    @Query("DELETE FROM store_settings")
    suspend fun clear(): Int
}
