package id.warung.monitor.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Identity of the warung printed on every receipt.
 *
 * One row, always [SINGLETON_ID]. `show_phone` and `show_tiktok` only hide the
 * row on the receipt; the saved value stays so the cashier can show it again.
 * `time_zone` is an IANA id (default `Asia/Makassar`) applied only when data
 * is displayed; timestamps themselves stay UTC epoch millis.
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
    @ColumnInfo(name = "time_zone", defaultValue = "Asia/Makassar")
    val timeZone: String = DEFAULT_TIME_ZONE,
) {
    companion object {
        /** The table holds exactly one row; this is its key. */
        const val SINGLETON_ID: Int = 1

        /** WITA, the warung's zone; stored as an IANA id, never as an offset. */
        const val DEFAULT_TIME_ZONE: String = "Asia/Makassar"
    }
}
