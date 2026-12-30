package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** WhatsApp Business style catalog CRUD: list, search, add, edit, delete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class CatalogScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val catalog = defaultPempekCatalog()

    @Test
    fun empty_catalog_shows_the_hint_instead_of_rows() {
        composeRule.setContent {
            CatalogScreen(catalog = emptyList(), onBack = {})
        }

        composeRule.onNodeWithText("Katalog masih kosong.", substring = true).assertExists()
        composeRule.onNodeWithTag("catalog-add").assertExists()
    }

    @Test
    fun rows_show_the_saved_products_and_search_filters_them() {
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onBack = {})
        }

        composeRule.onNodeWithTag("catalog-row-1").assertExists()
        composeRule.onNodeWithTag("catalog-row-7").assertExists()

        composeRule.onNodeWithTag("catalog-search").performTextInput("cuko")

        composeRule.onNodeWithTag("catalog-row-3").assertExists()
        composeRule.onNodeWithTag("catalog-row-4").assertExists()
        composeRule.onNodeWithTag("catalog-row-1").assertDoesNotExist()
    }

    @Test
    fun editing_a_row_reports_the_same_id_with_the_new_values() {
        var saved: CatalogProduct? = null
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onSave = { saved = it }, onBack = {})
        }

        composeRule.onNodeWithTag("catalog-edit-1").performClick()
        composeRule.onNodeWithTag("catalog-form-name").performTextReplacement("Pempek bulat besar")
        composeRule.onNodeWithTag("catalog-form-price").performTextReplacement("95000")
        composeRule.onNodeWithTag("catalog-form-save").assertIsEnabled().performClick()

        assertEquals("1", saved?.id)
        assertEquals("Pempek bulat besar", saved?.name)
        assertEquals(95_000L, saved?.price)
    }

    @Test
    fun adding_a_product_creates_a_new_id() {
        var saved: CatalogProduct? = null
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onSave = { saved = it }, onBack = {})
        }

        composeRule.onNodeWithTag("catalog-add").performClick()
        composeRule.onNodeWithTag("catalog-form-name").performTextInput("Es teh")
        composeRule.onNodeWithTag("catalog-form-price").performTextInput("5000")
        composeRule.onNodeWithTag("catalog-form-save").performClick()

        assertEquals("Es teh", saved?.name)
        assertEquals(5_000L, saved?.price)
        assertEquals(true, saved?.id?.startsWith("cat_"))
    }

    @Test
    fun save_stays_disabled_without_a_name_or_price() {
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onBack = {})
        }

        composeRule.onNodeWithTag("catalog-add").performClick()
        composeRule.onNodeWithTag("catalog-form-name").performTextInput("Tanpa harga")

        composeRule.onNodeWithTag("catalog-form-save").assertIsNotEnabled()
    }

    @Test
    fun delete_asks_for_confirmation_before_reporting_the_id() {
        var deleted: String? = null
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onDelete = { deleted = it }, onBack = {})
        }

        composeRule.onNodeWithTag("catalog-delete-1").performClick()
        assertNull(deleted)
        composeRule.onNodeWithText("Hapus produk?").assertExists()
        composeRule.onNodeWithText(
            "Riwayat pembelian yang memakai produk ini tetap tersimpan.",
            substring = true,
        ).assertExists()

        composeRule.onNodeWithTag("catalog-delete-confirm").performClick()

        assertEquals("1", deleted)
    }

    @Test
    fun material_toggle_allows_zero_price_and_saves_the_purchase_unit() {
        var saved: CatalogProduct? = null
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onSave = { saved = it }, onBack = {})
        }

        composeRule.onNodeWithTag("catalog-edit-1").performClick()
        composeRule.onNodeWithTag("catalog-form-visible-in-order").assertIsOn()
        composeRule.onNodeWithTag("catalog-form-price").performTextReplacement("")
        composeRule.onNodeWithTag("catalog-form-visible-in-order").performClick()
        composeRule.onNodeWithTag("catalog-form-visible-in-order").assertIsOff()
        composeRule.onNodeWithTag("catalog-form-purchase-unit-kg").performClick()
        composeRule.onNodeWithTag("catalog-form-save").assertIsEnabled().performClick()

        assertEquals(false, saved?.visibleInOrder)
        assertEquals(0L, saved?.price)
        assertEquals("kg", saved?.purchaseUnit)
    }

    @Test
    fun back_button_navigates_away() {
        var back = 0
        composeRule.setContent {
            CatalogScreen(catalog = catalog, onBack = { back += 1 })
        }

        composeRule.onNodeWithTag("catalog-back").performClick()

        assertEquals(1, back)
    }
}
