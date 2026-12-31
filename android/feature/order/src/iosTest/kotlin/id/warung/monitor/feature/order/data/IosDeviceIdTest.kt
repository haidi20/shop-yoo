package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.net.IosLanDiscovery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import platform.Foundation.NSUserDefaults

/**
 * The two iOS-only seams the transfer screen cannot run without.
 *
 * [IosDeviceId] must survive repeated reads (a restart writes a new id and the
 * same edit could then lose a tiebreak on the other phone), and
 * [IosLanDiscovery.localIpv4] must return either nothing or a real dotted quad
 * — never an empty string the manual address box would accept as a host.
 */
class IosDeviceIdTest {

    private val suiteName = "shop-yoo-test-device-id"

    @Test
    fun the_device_id_is_stable_across_reads() {
        val defaults = NSUserDefaults(suiteName = suiteName)
        defaults.removePersistentDomainForName(suiteName)
        try {
            val store = IosDeviceId(defaults)
            val first = store.current()
            assertTrue(first.isNotBlank())
            assertEquals(first, store.current())
            assertEquals(first, IosDeviceId(defaults).current())
        } finally {
            defaults.removePersistentDomainForName(suiteName)
        }
    }

    @Test
    fun a_cleared_store_gets_a_new_id_instead_of_an_empty_one() {
        val defaults = NSUserDefaults(suiteName = suiteName)
        defaults.removePersistentDomainForName(suiteName)
        try {
            val store = IosDeviceId(defaults)
            val first = store.current()
            defaults.removePersistentDomainForName(suiteName)
            val second = store.current()
            assertTrue(second.isNotBlank())
            assertTrue(first != second, "a fresh install must not reuse the old id")
        } finally {
            defaults.removePersistentDomainForName(suiteName)
        }
    }

    @Test
    fun the_manual_address_never_comes_back_empty() {
        // The simulator has an en0 address; a device without Wi-Fi returns
        // null, which the screen turns into "Port $port".
        val address = IosLanDiscovery().localIpv4()
        if (address != null) {
            assertNotNull(address, "null is the only allowed absence")
            assertTrue(address.isNotBlank())
            assertEquals(4, address.split('.').size, address)
        }
    }
}
