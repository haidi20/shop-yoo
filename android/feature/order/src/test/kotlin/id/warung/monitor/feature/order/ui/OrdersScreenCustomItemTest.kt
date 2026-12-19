package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import id.warung.monitor.feature.order.domain.CatalogProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A custom item reaches the saved catalog only when the cashier ticks the
 * catalog checkbox; by default it is a one-off line of this order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrdersScreenCustomItemTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun saving_a_custom_item_without_the_checkbox_keeps_the_catalog_untouched() {
        var saved: CatalogProduct? = null
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                catalog = emptyList(),
                onCatalogProductSaved = { saved = it },
            )
        }

        composeRule.onNodeWithContentDescription("Tambah item").performClick()
        composeRule.onNodeWithText("Buat item sendiri").performClick()
        composeRule.onNodeWithTag("custom-item-name").performTextInput("Es teh")
        composeRule.onNodeWithTag("custom-item-price").performTextInput("5000")
        composeRule.onNodeWithTag("custom-item-save").performClick()

        assertEquals(null, saved)
    }

    @Test
    fun checking_the_catalog_box_reports_the_custom_item() {
        var saved: CatalogProduct? = null
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                catalog = emptyList(),
                onCatalogProductSaved = { saved = it },
            )
        }

        composeRule.onNodeWithContentDescription("Tambah item").performClick()
        composeRule.onNodeWithText("Buat item sendiri").performClick()
        composeRule.onNodeWithTag("custom-item-name").performTextInput("Es teh")
        composeRule.onNodeWithTag("custom-item-price").performTextInput("5000")
        composeRule.onNodeWithTag("custom-item-save-to-catalog").performClick()
        composeRule.onNodeWithTag("custom-item-save").performClick()

        assertEquals("Es teh", saved?.name)
        assertEquals(5_000L, saved?.price)
        assertTrue(saved?.id?.startsWith("custom_") == true)
    }
}
