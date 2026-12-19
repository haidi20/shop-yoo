package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.graphics.Color
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.ProductSales
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The "Produk di laporan" sheet in the Products tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class ReportScreenVisibilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun product(id: String, show: Boolean) = CatalogProduct(
        id = id,
        name = "Produk $id",
        price = 10_000,
        badgeColor1 = Color(0xFF25D366),
        badgeColor2 = Color(0xFF0B6B33),
        badgeLabel = "P$id",
        showInReport = show,
    )

    private val products = ProductReport(
        totalQty = 2,
        revenue = 20_000,
        uniqueProducts = 1,
        rows = listOf(ProductSales("id:1", "Produk 1", "P1", 2, 20_000)),
    )

    @Test
    fun the_products_tab_counts_hidden_products_and_opens_the_sheet() {
        composeRule.setContent {
            ReportScreen(
                transactions = null,
                products = products,
                transactionsPeriod = ReportPeriodState(),
                productsPeriod = ReportPeriodState(),
                catalog = listOf(product("1", true), product("2", false)),
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("report-tab-products").performClick()
        composeRule.onNodeWithTag("report-products-visibility-row").assertExists()
        composeRule.onNodeWithText("1 produk disembunyikan").assertExists()

        composeRule.onNodeWithTag("report-products-manage").performClick()
        composeRule.onNodeWithTag("report-products-check-1").assertIsOn()
        composeRule.onNodeWithTag("report-products-check-2").assertIsOff()
    }

    @Test
    fun checking_a_product_reports_the_new_visibility() {
        val changes = mutableListOf<Pair<String, Boolean>>()
        composeRule.setContent {
            ReportScreen(
                transactions = null,
                products = products,
                transactionsPeriod = ReportPeriodState(),
                productsPeriod = ReportPeriodState(),
                catalog = listOf(product("1", true), product("2", false)),
                onBack = {},
                onCatalogVisibilityChange = { id, show -> changes += id to show },
            )
        }

        composeRule.onNodeWithTag("report-tab-products").performClick()
        composeRule.onNodeWithTag("report-products-manage").performClick()
        composeRule.onNodeWithTag("report-products-check-2").performClick()

        assertEquals(listOf("2" to true), changes)
    }
}
