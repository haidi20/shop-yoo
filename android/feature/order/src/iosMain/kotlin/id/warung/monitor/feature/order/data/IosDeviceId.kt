package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.newSyncUid
import platform.Foundation.NSUserDefaults

/**
 * Stable per-install id for iOS, stored in `NSUserDefaults`.
 *
 * Every exported row carries it as `device_id`, which is what LWW uses to
 * break a tie between two edits made in the same millisecond. Without it the
 * empty string would compare equal on both phones and the same edit could win
 * on one device and lose on the other.
 *
 * A reinstall produces a new id on purpose: the old one describes rows written
 * by an install that no longer exists, and reusing it would make two unrelated
 * devices look like the same writer.
 */
class IosDeviceId(
    private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) {
    fun current(): String {
        val stored = defaults.stringForKey(KEY)?.takeIf { it.isNotBlank() }
        if (stored != null) return stored
        val created = newSyncUid()
        defaults.setObject(created, KEY)
        return created
    }

    private companion object {
        const val KEY = "shop_yoo_device_id"
    }
}
