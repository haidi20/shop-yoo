package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression: switch and zone edits must reach the database after the
 * debounce, and rapid edits must collapse into the last value.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoreSettingsAutosaveTest {

    private fun autosave(scope: TestScope, saved: MutableList<StoreSettings>) =
        StoreSettingsAutosave(scope, debounceMillis = 400) { saved += it }

    @Test
    fun a_single_edit_is_saved_after_the_debounce() = runTest {
        val saved = mutableListOf<StoreSettings>()
        val autosave = autosave(this, saved)

        autosave.submit(StoreSettings(showPhone = false))
        runCurrent()
        assertEquals(emptyList<StoreSettings>(), saved)

        advanceTimeBy(401)
        runCurrent()
        assertEquals(listOf(StoreSettings(showPhone = false)), saved)
        // The draft stays until Room echoes the saved value back, so the
        // text field never falls back to a stale snapshot mid-typing.
        assertEquals(StoreSettings(showPhone = false), autosave.pending)
        autosave.onStoreEmitted(StoreSettings(showPhone = false))
        assertNull(autosave.pending)
    }

    @Test
    fun an_older_room_emission_does_not_drop_the_newest_draft() = runTest {
        val saved = mutableListOf<StoreSettings>()
        val autosave = autosave(this, saved)

        autosave.submit(StoreSettings(name = "Toko A"))
        advanceTimeBy(401)
        runCurrent()
        autosave.submit(StoreSettings(name = "Toko AB"))

        autosave.onStoreEmitted(StoreSettings(name = "Toko A"))
        assertEquals(StoreSettings(name = "Toko AB"), autosave.pending)

        advanceTimeBy(401)
        runCurrent()
        autosave.onStoreEmitted(StoreSettings(name = "Toko AB"))
        assertNull(autosave.pending)
    }

    @Test
    fun rapid_edits_are_collapsed_into_the_last_value() = runTest {
        val saved = mutableListOf<StoreSettings>()
        val autosave = autosave(this, saved)

        autosave.submit(StoreSettings(showPhone = false))
        advanceTimeBy(100)
        autosave.submit(StoreSettings(showPhone = false, showTiktok = false))
        advanceTimeBy(100)
        autosave.submit(StoreSettings(showTiktok = false, timeZone = TimeZoneSetting.Wib))
        advanceTimeBy(401)
        runCurrent()

        assertEquals(
            listOf(StoreSettings(showTiktok = false, timeZone = TimeZoneSetting.Wib)),
            saved,
        )
    }

    @Test
    fun flush_writes_the_pending_value_immediately() = runTest {
        val saved = mutableListOf<StoreSettings>()
        val autosave = autosave(this, saved)

        autosave.submit(StoreSettings(showPhone = false))
        autosave.flush()
        runCurrent()

        assertEquals(listOf(StoreSettings(showPhone = false)), saved)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, saved.size)
    }

    @Test
    fun cancel_drops_the_pending_value_after_delete() = runTest {
        val saved = mutableListOf<StoreSettings>()
        val autosave = autosave(this, saved)

        autosave.submit(StoreSettings(showPhone = false))
        autosave.cancel()
        advanceTimeBy(500)
        runCurrent()

        assertEquals(emptyList<StoreSettings>(), saved)
    }
}
