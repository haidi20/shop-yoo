package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import id.warung.monitor.feature.order.domain.StoreSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Logo CRUD page: preview, show switch, delete, and the back action. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class StoreLogoScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val onePixelPng = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT,
    )

    @Test
    fun without_a_logo_the_page_offers_both_sources_and_disables_delete() {
        composeRule.setContent {
            StoreLogoScreen(
                settings = StoreSettings(),
                onChange = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("logo-pick-gallery").assertExists()
        composeRule.onNodeWithTag("logo-pick-camera").assertExists()
        composeRule.onNodeWithTag("logo-preview").assertDoesNotExist()
        composeRule.onNodeWithTag("logo-delete").assertIsNotEnabled()
    }

    @Test
    fun stored_logo_is_previewed_and_delete_clears_it_after_confirmation() {
        var saved: StoreSettings? = null
        composeRule.setContent {
            WithAndroidPlatformUi {
                StoreLogoScreen(
                    settings = StoreSettings(logo = onePixelPng),
                    onChange = { saved = it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("logo-preview").assertExists()
        composeRule.onNodeWithTag("logo-delete").assertIsEnabled().performClick()

        composeRule.onNodeWithTag("logo-delete-confirm").assertExists()
        assertEquals(null, saved)

        composeRule.onNodeWithTag("logo-delete-confirm").performClick()

        assertEquals(null, saved?.logo)
    }

    @Test
    fun show_switch_is_reported_and_reflects_the_saved_value() {
        var saved: StoreSettings? = null
        composeRule.setContent {
            WithAndroidPlatformUi {
                StoreLogoScreen(
                    settings = StoreSettings(logo = onePixelPng, showLogo = true),
                    onChange = { saved = it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("logo-show-switch").assertIsOn().performClick()

        assertEquals(false, saved?.showLogo)
    }

    @Test
    fun hidden_logo_keeps_the_switch_off_until_the_cashier_turns_it_on() {
        var saved: StoreSettings? = null
        composeRule.setContent {
            WithAndroidPlatformUi {
                StoreLogoScreen(
                    settings = StoreSettings(logo = onePixelPng, showLogo = false),
                    onChange = { saved = it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("logo-show-switch").assertIsOff().performClick()

        assertTrue(saved?.showLogo == true)
        assertEquals(onePixelPng.toList(), saved?.logo?.toList())
    }

    @Test
    fun back_button_navigates_away() {
        var back = 0
        composeRule.setContent {
            StoreLogoScreen(
                settings = StoreSettings(),
                onChange = {},
                onBack = { back += 1 },
            )
        }

        composeRule.onNodeWithTag("logo-back").performClick()

        assertEquals(1, back)
    }
}
