package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * One saved order from the Create order screen.
 *
 * Money fields are kept as the raw text the cashier typed (`discount_percent`
 * column, now a rupiah nominal, `shipping_idr`, `tax_percent`) so reopening
 * an order reproduces the exact
 * form, while [grandTotal] is the computed number used by the history list.
 */
@Entity(
    tableName = "orders",
    indices = [
        Index(value = ["updated_at"], name = "index_orders_updated_at"),
        // The report reader walks the period by (created_at, id) keyset.
        Index(value = ["created_at", "id"], name = "index_orders_created_at_id"),
        // Global identity shared with Google Drive sync files.
        Index(value = ["uid"], name = "index_orders_uid", unique = true),
    ],
)
data class OrderEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "uid", defaultValue = "''")
    val uid: String = newSyncUid(),
    @ColumnInfo(name = "customer_name")
    val customerName: String,
    @ColumnInfo(name = "customer_phone")
    val customerPhone: String,
    @ColumnInfo(name = "date_text")
    val dateText: String,
    @ColumnInfo(name = "mode")
    val mode: String,
    @ColumnInfo(name = "payment_method")
    val paymentMethod: String,
    @ColumnInfo(name = "instructions")
    val instructions: String,
    // Historical column name: it used to hold a percent and now holds a
    // rupiah nominal converted by MIGRATION_14_15. Renaming the column would
    // force a table rebuild for no user-visible gain.
    @ColumnInfo(name = "discount_percent")
    val discountIdr: String,
    @ColumnInfo(name = "shipping_idr")
    val shippingIdr: String,
    @ColumnInfo(name = "tax_percent")
    val taxPercent: String,
    @ColumnInfo(name = "custom_charge_amount")
    val customChargeAmount: String,
    @ColumnInfo(name = "custom_charge_desc")
    val customChargeDesc: String,
    @ColumnInfo(name = "grand_total")
    val grandTotal: Long,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "updated_by", defaultValue = "''")
    val updatedBy: String = "",
)

/**
 * One product line of an order. `product_id` points at the catalog entry when
 * it still exists; name, price and badge label are copied so a receipt can be
 * rebuilt after the catalog changes or a custom item disappears.
 */
@Entity(
    tableName = "order_items",
    foreignKeys = [
        ForeignKey(
            entity = OrderEntity::class,
            parentColumns = ["id"],
            childColumns = ["order_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["order_id"], name = "index_order_items_order_id")],
)
data class OrderItemEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "order_id")
    val orderId: Long,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "subtitle")
    val subtitle: String?,
    @ColumnInfo(name = "price")
    val price: Long,
    @ColumnInfo(name = "qty")
    val qty: Int,
    @ColumnInfo(name = "badge_label")
    val badgeLabel: String,
    @ColumnInfo(name = "position")
    val position: Int,
)

/** An order with its lines, read by [OrderDao] in one transaction. */
data class OrderWithItems(
    @Embedded val order: OrderEntity,
    @Relation(parentColumn = "id", entityColumn = "order_id")
    val items: List<OrderItemEntity>,
)
