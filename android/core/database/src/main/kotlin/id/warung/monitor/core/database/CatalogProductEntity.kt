package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One product the cashier keeps in the local catalog.
 *
 * `id` is the same value an order line copies into `product_id`, so editing or
 * deleting a product never rewrites a saved receipt. Badge colors are stored
 * as ARGB ints; the order feature rebuilds its Compose colors from them.
 * `position` keeps the cashier's order stable across edits and restarts.
 */
@Entity(tableName = "catalog_products")
data class CatalogProductEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "subtitle")
    val subtitle: String?,
    @ColumnInfo(name = "price")
    val price: Long,
    @ColumnInfo(name = "badge_label")
    val badgeLabel: String,
    @ColumnInfo(name = "badge_color1")
    val badgeColor1: Int,
    @ColumnInfo(name = "badge_color2")
    val badgeColor2: Int,
    @ColumnInfo(name = "position")
    val position: Int,
)

/**
 * Singleton marker that the default catalog was copied into
 * [CatalogProductEntity] once.
 *
 * It stays seeded after the cashier deletes every product, so an intentionally
 * empty catalog is never refilled on the next start.
 */
@Entity(tableName = "catalog_meta")
data class CatalogMetaEntity(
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
