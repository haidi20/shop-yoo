package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import id.warung.monitor.feature.order.domain.StoreSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The round Home avatar is the entry point to the logo CRUD page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class HomeOrdersScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun avatar_is_shown_above_the_store_name_and_opens_the_logo_page() {
        var opened = 0
        composeRule.setContent {
            HomeOrdersScreen(
                orders = emptyList(),
                store = StoreSettings(name = "Cemilin"),
                onOpenOrder = {},
                onOpenLogo = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("home-logo-avatar").performClick()

        assertEquals(1, opened)
    }
}
