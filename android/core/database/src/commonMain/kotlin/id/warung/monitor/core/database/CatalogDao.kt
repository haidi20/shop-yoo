package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Local CRUD for the product catalog plus the one-time seed marker.
 *
 * Seeding is transactional: the defaults are copied and the marker is saved
 * together, so a crash midway can never leave a half-filled catalog that a
 * later run would seed again.
 */
@Dao
interface CatalogDao {

    @Query("SELECT * FROM catalog_products ORDER BY position ASC, name ASC")
    fun observeAll(): Flow<List<CatalogProductEntity>>

    @Query("SELECT * FROM catalog_products ORDER BY position ASC, name ASC")
    suspend fun all(): List<CatalogProductEntity>

    @Query(
        "SELECT * FROM catalog_products WHERE visible_in_order = 1 " +
            "ORDER BY position ASC, name ASC",
    )
    suspend fun orderVisible(): List<CatalogProductEntity>

    @Query("SELECT * FROM catalog_products WHERE id = :id")
    suspend fun find(id: String): CatalogProductEntity?

    @Query(
        "SELECT * FROM catalog_products WHERE updated_at >= :since " +
            "ORDER BY updated_at ASC, id ASC",
    )
    suspend fun syncChangesSince(since: Long): List<CatalogProductEntity>

    @Query("UPDATE catalog_products SET updated_by = :deviceId WHERE id = :id")
    suspend fun setUpdatedBy(id: String, deviceId: String): Int

    @Query("SELECT COUNT(*) FROM catalog_products")
    suspend fun count(): Int

    @Query("SELECT COALESCE(MAX(position), 0) FROM catalog_products")
    suspend fun maxPosition(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(product: CatalogProductEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(products: List<CatalogProductEntity>)

    @Query("DELETE FROM catalog_products WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("UPDATE catalog_products SET show_in_report = :show WHERE id = :id")
    suspend fun setShowInReport(id: String, show: Boolean): Int

    @Query(
        "UPDATE catalog_products SET show_in_report = :show, updated_at = :updatedAt, " +
            "updated_by = :deviceId WHERE id = :id",
    )
    suspend fun setShowInReportSynced(
        id: String,
        show: Boolean,
        updatedAt: Long,
        deviceId: String,
    ): Int

    @Query("SELECT seeded FROM catalog_meta WHERE id = ${CatalogMetaEntity.SINGLETON_ID}")
    suspend fun seeded(): Boolean?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMeta(meta: CatalogMetaEntity)

    /** Writes one product from an import, replacing the same id. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(products: List<CatalogProductEntity>)

    /**
     * Copies [defaults] in exactly once.
     *
     * The marker is saved last, inside the same transaction, and it is never
     * reset by a delete: a cashier who removes every product keeps an empty
     * catalog instead of getting the defaults back on restart.
     */
    @Transaction
    suspend fun seedIfUnseeded(defaults: List<CatalogProductEntity>) {
        if (seeded() == true) return
        insertAll(defaults)
        saveMeta(CatalogMetaEntity(seeded = true))
    }
}
