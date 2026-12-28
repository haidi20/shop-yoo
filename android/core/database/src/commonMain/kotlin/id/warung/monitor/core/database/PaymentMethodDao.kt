package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Local CRUD for the payment methods plus the one-time seed marker.
 *
 * Seeding is transactional: the defaults are copied and the marker is saved
 * together, so a crash midway can never leave a half-filled list that a later
 * run would seed again.
 */
@Dao
interface PaymentMethodDao {

    @Query("SELECT * FROM payment_methods ORDER BY position ASC, name ASC")
    fun observeAll(): Flow<List<PaymentMethodEntity>>

    @Query("SELECT * FROM payment_methods ORDER BY position ASC, name ASC")
    suspend fun all(): List<PaymentMethodEntity>

    @Query("SELECT * FROM payment_methods WHERE id = :id")
    suspend fun find(id: String): PaymentMethodEntity?

    @Query(
        "SELECT * FROM payment_methods WHERE updated_at >= :since " +
            "ORDER BY updated_at ASC, id ASC",
    )
    suspend fun syncChangesSince(since: Long): List<PaymentMethodEntity>

    @Query("UPDATE payment_methods SET updated_by = :deviceId WHERE id = :id")
    suspend fun setUpdatedBy(id: String, deviceId: String): Int

    @Query("SELECT COALESCE(MAX(position), 0) FROM payment_methods")
    suspend fun maxPosition(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(method: PaymentMethodEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(methods: List<PaymentMethodEntity>)

    @Query("DELETE FROM payment_methods WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("SELECT seeded FROM payment_method_meta WHERE id = ${PaymentMethodMetaEntity.SINGLETON_ID}")
    suspend fun seeded(): Boolean?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMeta(meta: PaymentMethodMetaEntity)

    /** Writes methods from an import, replacing the same ids. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(methods: List<PaymentMethodEntity>)

    /**
     * Copies [defaults] in exactly once.
     *
     * The marker is saved last, inside the same transaction, and it is never
     * reset by a delete: a cashier who removes every method keeps an empty
     * list instead of getting the defaults back on restart.
     */
    @Transaction
    suspend fun seedIfUnseeded(defaults: List<PaymentMethodEntity>) {
        if (seeded() == true) return
        insertAll(defaults)
        saveMeta(PaymentMethodMetaEntity(seeded = true))
    }
}
