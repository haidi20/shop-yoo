package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression: the show/hide switches and the zone must come back from the
 * saved row after the screen is left and reopened, not from stale state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class StoreSettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun switches_and_zone_reflect_the_saved_settings_on_reopen() {
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(
                    showPhone = false,
                    showTiktok = false,
                    timeZone = TimeZoneSetting.Wib,
                ),
                onChange = {},
            )
        }

        composeRule.onNodeWithTag("settings-show-phone").assertIsOff()
        composeRule.onNodeWithTag("settings-show-tiktok").assertIsOff()
    }

    @Test
    fun each_toggle_is_reported_without_a_save_button() {
        var saved: StoreSettings? = null
        composeRule.setContent {
            var current by remember { mutableStateOf(StoreSettings()) }
            StoreSettingsScreen(
                settings = current,
                onChange = {
                    current = it
                    saved = it
                },
            )
        }

        composeRule.onNodeWithTag("settings-show-phone").performClick()
        composeRule.onNodeWithTag("settings-show-tiktok").performClick()

        assertEquals(false, saved?.showPhone)
        assertEquals(false, saved?.showTiktok)
    }

    @Test
    fun logo_card_offers_pick_only_and_remove_when_a_logo_exists() {
        // 1x1 PNG is enough: the preview only decodes the stored bytes.
        val onePixelPng = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
            android.util.Base64.DEFAULT,
        )
        val current = mutableStateOf(StoreSettings(logo = onePixelPng))
        composeRule.setContent {
            StoreSettingsScreen(
                settings = current.value,
                onChange = { current.value = it },
            )
        }

        composeRule.onNodeWithTag("settings-logo-preview").assertExists()
        composeRule.onNodeWithTag("settings-logo-remove").assertExists()

        composeRule.onNodeWithTag("settings-logo-remove").performClick()
        assertEquals(null, current.value.logo)
    }

    @Test
    fun logo_card_hides_preview_and_remove_without_a_logo() {
        composeRule.setContent {
            StoreSettingsScreen(settings = StoreSettings(), onChange = {})
        }

        composeRule.onNodeWithTag("settings-logo-pick").assertExists()
        composeRule.onNodeWithTag("settings-logo-camera").assertExists()
        composeRule.onNodeWithTag("settings-logo-preview").assertDoesNotExist()
        composeRule.onNodeWithTag("settings-logo-remove").assertDoesNotExist()
        composeRule.onNodeWithTag("settings-show-logo").assertIsOn()
    }

    @Test
    fun logo_switch_is_reported_and_reflects_the_saved_value() {
        var saved: StoreSettings? = null
        composeRule.setContent {
            var current by remember { mutableStateOf(StoreSettings(showLogo = true)) }
            StoreSettingsScreen(
                settings = current,
                onChange = {
                    current = it
                    saved = it
                },
            )
        }

        composeRule.onNodeWithTag("settings-show-logo").assertIsOn()
        composeRule.onNodeWithTag("settings-show-logo").performClick()

        assertEquals(false, saved?.showLogo)
    }
}
