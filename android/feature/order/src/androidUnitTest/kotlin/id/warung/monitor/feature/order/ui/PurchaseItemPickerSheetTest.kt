package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PriceSuggestionMatch
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.TimeZone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class PurchaseItemPickerSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val catalog = listOf(
        product("p1", "Gula pasir", "kg"),
        product("p2", "Telur ayam", "dus"),
        product("p3", "Kopi bubuk", "pack"),
    )

    private fun product(id: String, name: String, unit: String) = CatalogProduct(
        id = id,
        name = name,
        subtitle = null,
        price = 10_000L,
        badgeColor1 = Color(0xFF25D366),
        badgeColor2 = Color(0xFF0B6B33),
        badgeLabel = name.take(2).uppercase(),
        purchaseUnit = unit,
    )

    @Test
    fun multi_select_survives_search_and_confirms_in_catalog_order() {
        var confirmed: List<CatalogProduct>? = null
        var dismissed = 0
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = catalog,
                existingProductIds = emptySet(),
                supplierKey = "toko-sinar",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = { dismissed += 1 },
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ -> null },
                onConfirm = { confirmed = it },
            )
        }

        composeRule.onNodeWithTag("purchase-picker-row-p1").performClick()
        composeRule.onNodeWithTag("purchase-picker-search-input").performTextInput("telur")
        composeRule.onNodeWithTag("purchase-picker-row-p1").assertDoesNotExist()
        composeRule.onNodeWithTag("purchase-picker-row-p2").performClick()
        composeRule.onNodeWithTag("purchase-picker-count").assertTextEquals("2 dipilih")
        composeRule.onNodeWithText("Tambahkan 2 barang").performClick()

        assertEquals(listOf("p1", "p2"), confirmed?.map { it.id })
        assertEquals(0, dismissed)
    }

    @Test
    fun confirming_without_a_selection_shows_the_inline_error() {
        var confirmed: List<CatalogProduct>? = null
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = catalog,
                existingProductIds = emptySet(),
                supplierKey = "",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ -> null },
                onConfirm = { confirmed = it },
            )
        }

        composeRule.onNodeWithTag("purchase-picker-confirm").performClick()

        composeRule.onNodeWithTag("purchase-picker-selection-error").assertExists()
        assertNull(confirmed)
    }

    @Test
    fun empty_catalog_offers_open_catalog_and_close_actions() {
        var dismissed = 0
        var openedCatalog = 0
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = emptyList(),
                existingProductIds = emptySet(),
                supplierKey = "",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = { dismissed += 1 },
                onOpenCatalog = { openedCatalog += 1 },
                onSuggestPrice = { _, _, _ -> null },
                onConfirm = {},
            )
        }

        composeRule.onNodeWithTag("purchase-picker-empty-catalog").assertExists()
        composeRule.onNodeWithTag("purchase-picker-open-catalog").performClick()
        composeRule.onNodeWithTag("purchase-picker-confirm").performClick()

        assertEquals(1, openedCatalog)
        assertEquals(1, dismissed)
    }

    @Test
    fun products_already_in_the_purchase_are_disabled() {
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = catalog.take(2),
                existingProductIds = setOf("p1"),
                supplierKey = "",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ -> null },
                onConfirm = {},
            )
        }

        composeRule.onNodeWithTag("purchase-picker-row-p1").assertIsNotEnabled()
        composeRule.onNodeWithTag("purchase-picker-row-p2").assertIsEnabled()
        composeRule.onNodeWithTag("purchase-picker-row-p1").performClick()
        composeRule.onNodeWithTag("purchase-picker-count").assertTextEquals("0 dipilih")
    }

    @Test
    fun all_products_already_added_shows_close_and_dismisses() {
        var allAddedDismissed = 0
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = catalog.take(2),
                existingProductIds = setOf("p1", "p2"),
                supplierKey = "",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = { allAddedDismissed += 1 },
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ -> null },
                onConfirm = {},
            )
        }

        composeRule.onNodeWithTag("purchase-picker-all-added").assertExists()
        composeRule.onNodeWithTag("purchase-picker-confirm").performClick()
        assertEquals(1, allAddedDismissed)
    }

    @Test
    fun price_lookup_does_not_repeat_on_an_unrelated_recomposition() {
        var lookups = 0
        val tick = mutableStateOf(0)
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = catalog,
                existingProductIds = emptySet(),
                supplierKey = "toko-sinar",
                colors = if (tick.value % 2 == 0) DarkOrderColors else LightOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ ->
                    lookups += 1
                    null
                },
                onConfirm = {},
            )
        }

        composeRule.waitUntil(timeoutMillis = 2_000) { lookups > 0 }
        val settled = lookups
        composeRule.runOnIdle { tick.value += 1 }
        composeRule.waitForIdle()

        assertEquals(settled, lookups)
    }

    @Test
    fun only_rows_that_are_laid_out_trigger_a_price_lookup() {
        var lookups = 0
        val largeCatalog = (1..200).map { index ->
            product("p$index", "Barang $index", "kg")
        }
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = largeCatalog,
                existingProductIds = emptySet(),
                supplierKey = "toko-sinar",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ ->
                    lookups += 1
                    null
                },
                onConfirm = {},
            )
        }

        composeRule.waitUntil(timeoutMillis = 2_000) { lookups > 0 }
        composeRule.waitForIdle()

        assertTrue(lookups < largeCatalog.size, "lookups=$lookups for a 200-row catalog")
    }

    @Test
    fun scrolling_requests_each_row_at_most_once() {
        val requested = mutableListOf<String>()
        val largeCatalog = (1..200).map { index ->
            product("p$index", "Barang $index", "kg")
        }
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = largeCatalog,
                existingProductIds = emptySet(),
                supplierKey = "toko-sinar",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { productId, _, _ ->
                    requested += productId
                    null
                },
                onConfirm = {},
            )
        }

        composeRule.waitUntil(timeoutMillis = 2_000) { requested.isNotEmpty() }
        assertTrue(
            "p100" !in requested,
            "off-screen rows must not be requested before they are laid out",
        )

        composeRule.onNodeWithTag("purchase-picker-list").performScrollToIndex(120)
        composeRule.waitUntil(timeoutMillis = 2_000) { requested.any { it == "p120" || it == "p121" } }
        composeRule.onNodeWithTag("purchase-picker-list").performScrollToIndex(0)
        composeRule.waitForIdle()

        assertEquals(
            requested.size,
            requested.distinct().size,
            "a row must be requested once per sheet, not on every scroll: $requested",
        )
        assertTrue("p1" !in requested.drop(1), "first row must not be re-requested")
    }

    @Test
    fun laid_out_rows_share_one_batch_call_instead_of_one_call_per_row() {
        val batchSizes = mutableListOf<Int>()
        var singleCalls = 0
        val largeCatalog = (1..200).map { index ->
            product("p$index", "Barang $index", "kg")
        }
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = largeCatalog,
                existingProductIds = emptySet(),
                supplierKey = "toko-sinar",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ ->
                    singleCalls += 1
                    null
                },
                onSuggestPrices = { lookups, _ ->
                    batchSizes += lookups.size
                    List(lookups.size) { null }
                },
                onConfirm = {},
            )
        }

        composeRule.waitUntil(timeoutMillis = 2_000) { batchSizes.isNotEmpty() }
        composeRule.waitForIdle()

        assertEquals(0, singleCalls, "the batch path must replace the per-row path")
        assertTrue(batchSizes.any { it > 1 }, "expected a multi-row batch, got $batchSizes")
        assertTrue(
            batchSizes.size < largeCatalog.size,
            "one batch per window, not one per row: $batchSizes",
        )
    }

    @Test
    fun batch_results_are_mapped_to_each_row() {
        val largeCatalog = listOf(
            product("p1", "Gula pasir", "kg"),
            product("p2", "Telur ayam", "dus"),
        )
        composeRule.setContent {
            PurchaseItemPickerSheet(
                catalog = largeCatalog,
                existingProductIds = emptySet(),
                supplierKey = "toko-sinar",
                colors = DarkOrderColors,
                timeZone = TimeZone.UTC,
                onDismiss = {},
                onOpenCatalog = {},
                onSuggestPrice = { _, _, _ -> null },
                onSuggestPrices = { lookups, _ ->
                    lookups.map { lookup ->
                        if (lookup.productId == "p2") {
                            PriceSuggestion(
                                priceIdr = 55_000L,
                                supplierName = "Toko Sinar",
                                purchasedAt = 1L,
                                matchKind = PriceSuggestionMatch.SameSupplier,
                            )
                        } else {
                            null
                        }
                    }
                },
                onConfirm = {},
            )
        }

        composeRule.waitUntil(timeoutMillis = 2_000) {
            composeRule.onAllNodesWithText("Rp 55.000").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("purchase-picker-row-p2")
            .assert(hasContentDescription("Rp 55.000", substring = true))
        composeRule.onNodeWithTag("purchase-picker-row-p1")
            .assert(hasContentDescription("belum ada harga", substring = true))
    }
}
