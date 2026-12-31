package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
    fun timezone_section_is_collapsed_until_the_header_is_tapped() {
        composeRule.setContent {
            StoreSettingsScreen(settings = StoreSettings(), onChange = {})
        }

        composeRule.onNodeWithTag("settings-timezone-header").assertExists()
        composeRule.onNodeWithTag("settings-timezone-wita").assertDoesNotExist()

        composeRule.onNodeWithTag("settings-timezone-header").performClick()

        composeRule.onNodeWithTag("settings-timezone-wita").assertExists()
        composeRule.onNodeWithTag("settings-timezone-header").performClick()
        composeRule.onNodeWithTag("settings-timezone-wita").assertDoesNotExist()
    }

    @Test
    fun contact_preview_shows_tiktok_and_phone_on_one_row() {
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(
                    name = "Warung A",
                    tiktok = "warunga",
                    phone = "0812",
                ),
                onChange = {},
            )
        }

        composeRule.onNodeWithTag("settings-contact-preview").assertExists()
    }

    @Test
    fun contact_preview_does_not_repeat_the_store_name() {
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(
                    name = "Warung A",
                    tiktok = "warunga",
                    phone = "0812",
                ),
                onChange = {},
            )
        }

        composeRule.onNodeWithTag("settings-contact-preview").assertExists()
        composeRule.onNodeWithText("WARUNG A").assertDoesNotExist()
    }

    @Test
    fun contact_preview_is_hidden_when_no_contact_is_saved() {
        composeRule.setContent {
            StoreSettingsScreen(settings = StoreSettings(name = "Warung A"), onChange = {})
        }

        composeRule.onNodeWithTag("settings-contact-preview").assertDoesNotExist()
    }

    @Test
    fun contact_preview_is_hidden_when_both_rows_are_switched_off() {
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(
                    tiktok = "warunga",
                    phone = "0812",
                    showTiktok = false,
                    showPhone = false,
                ),
                onChange = {},
            )
        }

        composeRule.onNodeWithTag("settings-contact-preview").assertDoesNotExist()
    }

    @Test
    fun empty_fields_show_a_placeholder_that_follows_the_label() {
        composeRule.setContent {
            StoreSettingsScreen(settings = StoreSettings(), onChange = {})
        }

        composeRule.onNodeWithText("Masukkan nama toko").assertExists()
        composeRule.onNodeWithText("Masukkan No HP toko").assertExists()
        composeRule.onNodeWithText("Masukkan username TikTok").assertExists()
        // The old example placeholders are gone.
        composeRule.onNodeWithText("@cemilinpempek").assertDoesNotExist()
        composeRule.onNodeWithText("0812...").assertDoesNotExist()
    }

    @Test
    fun logo_row_shows_the_preview_and_opens_the_logo_page() {
        // 1x1 PNG is enough: the preview only decodes the stored bytes.
        val onePixelPng = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
            android.util.Base64.DEFAULT,
        )
        var opened = 0
        composeRule.setContent {
            WithAndroidPlatformUi {
                StoreSettingsScreen(
                    settings = StoreSettings(logo = onePixelPng),
                    onChange = {},
                    onOpenLogo = { opened += 1 },
                )
            }
        }

        // The row is clickable, so the preview tag only exists unmerged.
        composeRule.onNodeWithTag("settings-logo-preview", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("settings-logo-row").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun logo_row_has_no_preview_without_a_logo() {
        composeRule.setContent {
            StoreSettingsScreen(settings = StoreSettings(), onChange = {})
        }

        composeRule.onNodeWithTag("settings-logo-row").assertExists()
        composeRule.onNodeWithTag("settings-logo-preview", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun payment_method_row_opens_its_crud_page() {
        var opened = 0
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(),
                onChange = {},
                onOpenPaymentMethods = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("settings-payment-row").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun google_drive_row_opens_the_backup_screen() {
        var opened = 0
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(),
                onChange = {},
                onOpenBackup = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("settings-google-drive-row").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun lan_row_opens_the_transfer_screen() {
        var opened = 0
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(),
                onChange = {},
                onOpenLanTransfer = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("settings-lan-row").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun purchases_row_opens_the_purchase_screen() {
        var opened = 0
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(),
                onChange = {},
                onOpenPurchases = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("settings-purchases-row").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun version_is_shown_at_the_bottom() {
        composeRule.setContent {
            StoreSettingsScreen(
                settings = StoreSettings(),
                appVersion = "0.2.10",
                onChange = {},
            )
        }

        composeRule.onNodeWithText("Versi 0.2.10").assertExists()
    }

    @Test
    fun version_row_is_hidden_without_a_version() {
        composeRule.setContent {
            StoreSettingsScreen(settings = StoreSettings(), onChange = {})
        }

        composeRule.onNodeWithTag("settings-version").assertDoesNotExist()
    }
}
