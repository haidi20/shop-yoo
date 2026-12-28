package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One payment method the cashier offers on the order form.
 *
 * Orders copy the chosen name into `orders.payment_method`, so editing or
 * deleting a method never rewrites a saved receipt. `position` keeps the
 * cashier's order stable across edits and restarts.
 */
@Entity(tableName = "payment_methods")
data class PaymentMethodEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "updated_at", defaultValue = "0")
    val updatedAt: Long = 0,
    @ColumnInfo(name = "updated_by", defaultValue = "''")
    val updatedBy: String = "",
)

/**
 * Singleton marker that the default payment methods were copied into
 * [PaymentMethodEntity] once.
 *
 * It stays seeded after the cashier deletes every method, so an intentionally
 * empty list is never refilled on the next start.
 */
@Entity(tableName = "payment_method_meta")
data class PaymentMethodMetaEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = SINGLETON_ID,
    @ColumnInfo(name = "seeded")
    val seeded: Boolean,
) {
    companion object {
        /** The table holds at most one row; this is its key. */
        const val SINGLETON_ID: Int = 1
    }
}
