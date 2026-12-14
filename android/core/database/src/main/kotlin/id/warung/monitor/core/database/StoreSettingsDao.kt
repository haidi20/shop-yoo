package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Reads and writes the single [StoreSettingsEntity] row. */
@Dao
interface StoreSettingsDao {

    @Query("SELECT * FROM store_settings WHERE id = ${StoreSettingsEntity.SINGLETON_ID}")
    suspend fun settings(): StoreSettingsEntity?

    @Query("SELECT * FROM store_settings WHERE id = ${StoreSettingsEntity.SINGLETON_ID}")
    fun observe(): Flow<StoreSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(row: StoreSettingsEntity)
}
