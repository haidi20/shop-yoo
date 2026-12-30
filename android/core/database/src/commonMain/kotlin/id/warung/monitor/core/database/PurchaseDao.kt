package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Local CRUD for supplier purchases. */
@Dao
interface PurchaseDao {

    @Transaction
    @Query("SELECT * FROM purchases ORDER BY purchased_at DESC, id DESC")
    fun observeAll(): Flow<List<PurchaseWithItems>>

    @Transaction
    @Query("SELECT * FROM purchases ORDER BY purchased_at DESC, id DESC")
    suspend fun all(): List<PurchaseWithItems>

    @Transaction
    @Query("SELECT * FROM purchases WHERE id = :id")
    suspend fun find(id: Long): PurchaseWithItems?

    @Transaction
    @Query("SELECT * FROM purchases WHERE uid = :uid")
    suspend fun findByUid(uid: String): PurchaseWithItems?

    @Transaction
    @Query("SELECT * FROM purchases WHERE updated_at >= :since ORDER BY updated_at ASC, id ASC")
    suspend fun syncChangesSince(since: Long): List<PurchaseWithItems>

    @Query(
        """
        SELECT supplier_name AS supplierName,
               supplier_key AS supplierKey,
               COALESCE(MAX(updated_at), 0) AS newest
        FROM purchases
        WHERE supplier_key <> ''
        GROUP BY supplier_key
        ORDER BY newest DESC
        LIMIT :limit
        """,
    )
    suspend fun recentSuppliers(limit: Int): List<RecentSupplier>

    @Query("SELECT COUNT(*) FROM purchases WHERE TRIM(supplier_name) = ''")
    suspend fun countWithoutSupplier(): Int

    @Query(
        """
        SELECT pi.unit_price AS unitPrice,
               pi.unit AS unit,
               p.supplier_name AS supplierName,
               p.supplier_key AS supplierKey,
               p.purchased_at AS purchasedAt
        FROM purchase_items pi
        JOIN purchases p ON p.id = pi.purchase_id
        WHERE pi.product_id = :productId AND pi.unit = :unit AND pi.unit_price > 0
        ORDER BY p.purchased_at DESC, pi.id DESC
        LIMIT :limit
        """,
    )
    suspend fun priceHistory(
        productId: String,
        unit: String,
        limit: Int = 8,
    ): List<PurchasePriceRow>

    @Insert
    suspend fun insertPurchase(purchase: PurchaseEntity): Long

    @Insert
    suspend fun insertItems(items: List<PurchaseItemEntity>)

    @Update
    suspend fun updatePurchase(purchase: PurchaseEntity): Int

    @Query("DELETE FROM purchase_items WHERE purchase_id = :purchaseId")
    suspend fun deleteItems(purchaseId: Long): Int

    @Query("DELETE FROM purchases WHERE id = :id")
    suspend fun delete(id: Long): Int

    @Query("DELETE FROM purchases WHERE uid = :uid")
    suspend fun deleteByUid(uid: String): Int

    @Query("UPDATE purchases SET updated_by = :deviceId WHERE uid = :uid")
    suspend fun setUpdatedBy(uid: String, deviceId: String): Int

    @Query("SELECT COUNT(*) FROM purchases")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPurchase(purchase: PurchaseEntity)

    @Transaction
    suspend fun upsertImported(purchase: PurchaseEntity, items: List<PurchaseItemEntity>) {
        upsertPurchase(purchase)
        deleteItems(purchase.id)
        insertItems(items.map { it.copy(id = 0, purchaseId = purchase.id) })
    }

    @Transaction
    suspend fun insert(purchase: PurchaseEntity, items: List<PurchaseItemEntity>): Long {
        val id = insertPurchase(purchase)
        insertItems(items.map { it.copy(purchaseId = id) })
        return id
    }

    @Transaction
    suspend fun replace(purchase: PurchaseEntity, items: List<PurchaseItemEntity>): Int {
        val updated = updatePurchase(purchase)
        if (updated > 0) {
            deleteItems(purchase.id)
            insertItems(items.map { it.copy(purchaseId = purchase.id) })
        }
        return updated
    }
}

data class RecentSupplier(
    val supplierName: String,
    val supplierKey: String,
    val newest: Long,
)

data class PurchasePriceRow(
    val unitPrice: Long,
    val unit: String,
    val supplierName: String,
    val supplierKey: String,
    val purchasedAt: Long,
)
