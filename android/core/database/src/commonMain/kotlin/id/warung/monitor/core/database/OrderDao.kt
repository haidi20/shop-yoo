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
    suspend fun all(): List<OrderWithItems>

    /** One-row refresh trigger: never reads rows or `order_items`. */
    @Query("SELECT COUNT(*) AS count, COALESCE(MAX(updated_at), 0) AS newest FROM orders")
    fun observeRevision(): Flow<OrderRevision>

    @Query(
        """
        SELECT COUNT(*) AS orderCount,
               COALESCE(SUM(grand_total), 0) AS revenue,
               COUNT(DISTINCT CASE
                   WHEN TRIM(customer_phone, ' ' || CHAR(9) || CHAR(10) || CHAR(13)) <> ''
                   THEN LOWER(TRIM(customer_phone, ' ' || CHAR(9) || CHAR(10) || CHAR(13)))
               END) AS distinctPhones,
               COALESCE(SUM(CASE
                   WHEN TRIM(customer_phone, ' ' || CHAR(9) || CHAR(10) || CHAR(13)) = ''
                   THEN 1 ELSE 0
               END), 0) AS anonymousOrders
        FROM orders
        """,
    )
    fun observeTotals(): Flow<OrderTotals>

    @Query(
        """
        SELECT created_at AS createdAt, grand_total AS grandTotal
        FROM orders
        WHERE created_at >= :start AND created_at < :end
        ORDER BY created_at ASC, id ASC
        """,
    )
    fun observeChart(start: Long, end: Long): Flow<List<OrderChartPoint>>

    /** First keyset page of orders whose `created_at` is inside `[start, end)`. */
    @Transaction
    @Query(
        """
        SELECT * FROM orders
        WHERE created_at >= :start AND created_at < :end
        ORDER BY created_at DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun pageFirst(start: Long, end: Long, limit: Int): List<OrderWithItems>

    /** Next keyset page after `(cursorCreatedAt, cursorId)`, newest first. */
    @Transaction
    @Query(
        """
        SELECT * FROM orders
        WHERE created_at >= :start AND created_at < :end
          AND (created_at, id) < (:cursorCreatedAt, :cursorId)
        ORDER BY created_at DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun pageAfter(
        start: Long,
        end: Long,
        cursorCreatedAt: Long,
        cursorId: Long,
        limit: Int,
    ): List<OrderWithItems>

    @Query("SELECT COUNT(*) FROM orders WHERE created_at >= :start AND created_at < :end")
    suspend fun countInRange(start: Long, end: Long): Int

    @Transaction
    @Query("SELECT * FROM orders WHERE id = :id")
    suspend fun find(id: Long): OrderWithItems?

    @Transaction
    @Query("SELECT * FROM orders WHERE uid = :uid")
    suspend fun findByUid(uid: String): OrderWithItems?

    /** Incremental sync feed: rows written at or after the device watermark. */
    @Transaction
    @Query("SELECT * FROM orders WHERE updated_at >= :since ORDER BY updated_at ASC, id ASC")
    suspend fun syncChangesSince(since: Long): List<OrderWithItems>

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

    @Query("DELETE FROM orders WHERE uid = :uid")
    suspend fun deleteByUid(uid: String): Int

    @Query("UPDATE orders SET updated_by = :deviceId WHERE uid = :uid")
    suspend fun setUpdatedBy(uid: String, deviceId: String): Int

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

/** Single-row summary used to refresh derived screens without loading orders. */
data class OrderRevision(
    val count: Long,
    val newest: Long,
)

/** Keyset position for paging ordered by `(created_at DESC, id DESC)`. */
data class OrderCursor(
    val createdAt: Long,
    val id: Long,
)
