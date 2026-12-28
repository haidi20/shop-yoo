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
 * `logo` is the already-downscaled PNG shown on the receipt header, null when
 * the store has no logo. It lives in this row so a logo can never outlive the
 * settings it belongs to.
 * `show_logo` hides the logo on the receipt without deleting it.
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
    @ColumnInfo(name = "logo")
    val logo: ByteArray? = null,
    @ColumnInfo(name = "show_logo", defaultValue = "1")
    val showLogo: Boolean = true,
    @ColumnInfo(name = "updated_at", defaultValue = "0")
    val updatedAt: Long = 0,
    @ColumnInfo(name = "updated_by", defaultValue = "''")
    val updatedBy: String = "",
) {
    // Room entities compare by value; the logo needs its own equals/hashCode.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StoreSettingsEntity) return false
        return id == other.id &&
            name == other.name &&
            phone == other.phone &&
            tiktok == other.tiktok &&
            showPhone == other.showPhone &&
            showTiktok == other.showTiktok &&
            timeZone == other.timeZone &&
            logo.contentEquals(other.logo) &&
            showLogo == other.showLogo &&
            updatedAt == other.updatedAt &&
            updatedBy == other.updatedBy
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + name.hashCode()
        result = 31 * result + phone.hashCode()
        result = 31 * result + tiktok.hashCode()
        result = 31 * result + showPhone.hashCode()
        result = 31 * result + showTiktok.hashCode()
        result = 31 * result + timeZone.hashCode()
        result = 31 * result + (logo?.contentHashCode() ?: 0)
        result = 31 * result + showLogo.hashCode()
        result = 31 * result + updatedAt.hashCode()
        result = 31 * result + updatedBy.hashCode()
        return result
    }

    companion object {
        /** The table holds exactly one row; this is its key. */
        const val SINGLETON_ID: Int = 1

        /** WITA, the warung's zone; stored as an IANA id, never as an offset. */
        const val DEFAULT_TIME_ZONE: String = "Asia/Makassar"
    }
}
