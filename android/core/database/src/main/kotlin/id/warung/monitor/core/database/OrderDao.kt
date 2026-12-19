package id.warung.monitor.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Local CRUD for saved orders.
 *
 * Writes are transactional: an order row and its lines are always stored
 * together, and replacing lines happens only after the parent row exists.
 * Reads with `@Transaction` keep `OrderWithItems` consistent while a write runs.
 */
@Dao
interface OrderDao {

    @Transaction
    @Query("SELECT * FROM orders ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<OrderWithItems>>

    @Transaction
    @Query("SELECT * FROM orders ORDER BY updated_at DESC")
    suspend fun all(): List<OrderWithItems>

    @Transaction
    @Query("SELECT * FROM orders WHERE id = :id")
    suspend fun find(id: Long): OrderWithItems?

    @Insert
    suspend fun insertOrder(order: OrderEntity): Long

    @Insert
    suspend fun insertItems(items: List<OrderItemEntity>)

    @Update
    suspend fun updateOrder(order: OrderEntity): Int

    @Query("DELETE FROM order_items WHERE order_id = :orderId")
    suspend fun deleteItems(orderId: Long): Int

    @Query("DELETE FROM orders WHERE id = :id")
    suspend fun delete(id: Long): Int

    @Query("SELECT COUNT(*) FROM orders")
    suspend fun count(): Int

    /**
     * Writes one imported order with its lines, replacing the same id.
     *
     * The row keeps the id of the file (unlike [insert]), so re-importing a
     * backup lines up with the exported database and the report keeps its
     * numbers. `REPLACE` is what makes an upsert idempotent; the lines are
     * rewritten inside the same transaction. Line ids are dropped (`0`) so
     * Room assigns fresh ones: an item id from another device could collide,
     * and nothing references an item by id.
     */
    @Transaction
    suspend fun upsertImported(order: OrderEntity, items: List<OrderItemEntity>) {
        upsertOrder(order)
        deleteItems(order.id)
        insertItems(items.map { it.copy(id = 0, orderId = order.id) })
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOrder(order: OrderEntity)

    /** Inserts an order and its lines atomically; returns the new order id. */
    @Transaction
    suspend fun insert(order: OrderEntity, items: List<OrderItemEntity>): Long {
        val id = insertOrder(order)
        insertItems(items.map { it.copy(orderId = id) })
        return id
    }

    /**
     * Replaces the lines of an existing order. Returns 0 when the row is gone,
     * in which case the lines are left untouched.
     */
    @Transaction
    suspend fun replace(order: OrderEntity, items: List<OrderItemEntity>): Int {
        val updated = updateOrder(order)
        if (updated > 0) {
            deleteItems(order.id)
            insertItems(items.map { it.copy(orderId = order.id) })
        }
        return updated
    }
}
