package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Identity of the warung printed on every receipt.
 *
 * One row, always [SINGLETON_ID]. `show_phone` and `show_tiktok` only hide the
 * row on the receipt; the saved value stays so the cashier can show it again.
 */
@Entity(tableName = "store_settings")
data class StoreSettingsEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = SINGLETON_ID,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "phone")
    val phone: String,
    @ColumnInfo(name = "tiktok")
    val tiktok: String,
    @ColumnInfo(name = "show_phone")
    val showPhone: Boolean,
    @ColumnInfo(name = "show_tiktok")
    val showTiktok: Boolean,
) {
    companion object {
        /** The table holds exactly one row; this is its key. */
        const val SINGLETON_ID: Int = 1
    }
}
