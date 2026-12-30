package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * One purchase from a supplier.
 *
 * Money is stored in whole rupiah, while line quantities use thousandths so
 * decimal weights such as 2.5 kg stay exact. `uid` and `updated_by` are the
 * sync identity shared with Google Drive backups.
 */
@Entity(
    tableName = "purchases",
    indices = [
        Index(value = ["updated_at"], name = "index_purchases_updated_at"),
        Index(value = ["purchased_at", "id"], name = "index_purchases_purchased_at_id"),
        Index(
            value = ["supplier_key", "purchased_at"],
            name = "index_purchases_supplier_key",
        ),
        Index(value = ["uid"], name = "index_purchases_uid", unique = true),
    ],
)
data class PurchaseEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "uid", defaultValue = "''")
    val uid: String = newSyncUid(),
    @ColumnInfo(name = "supplier_name")
    val supplierName: String,
    @ColumnInfo(name = "supplier_key")
    val supplierKey: String,
    @ColumnInfo(name = "purchased_at")
    val purchasedAt: Long,
    @ColumnInfo(name = "items_total")
    val itemsTotal: Long,
    @ColumnInfo(name = "shipping_idr")
    val shippingIdr: Long,
    @ColumnInfo(name = "discount_idr")
    val discountIdr: Long,
    @ColumnInfo(name = "total_idr")
    val totalIdr: Long,
    @ColumnInfo(name = "paid_idr")
    val paidIdr: Long,
    @ColumnInfo(name = "note")
    val note: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "updated_by", defaultValue = "''")
    val updatedBy: String = "",
)

/** One catalog product line snapshot inside a purchase. */
@Entity(
    tableName = "purchase_items",
    foreignKeys = [
        ForeignKey(
            entity = PurchaseEntity::class,
            parentColumns = ["id"],
            childColumns = ["purchase_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["purchase_id"], name = "index_purchase_items_purchase_id"),
        Index(
            value = ["product_id", "unit"],
            name = "index_purchase_items_product_unit",
        ),
    ],
)
data class PurchaseItemEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "purchase_id")
    val purchaseId: Long,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "unit")
    val unit: String,
    @ColumnInfo(name = "qty_milli")
    val qtyMilli: Long,
    @ColumnInfo(name = "unit_price")
    val unitPrice: Long,
    @ColumnInfo(name = "subtotal")
    val subtotal: Long,
    @ColumnInfo(name = "position")
    val position: Int,
)

/** A purchase with its lines, read in one transaction. */
data class PurchaseWithItems(
    @Embedded val purchase: PurchaseEntity,
    @Relation(parentColumn = "id", entityColumn = "purchase_id")
    val items: List<PurchaseItemEntity>,
)
