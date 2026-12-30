package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.feature.order.domain.Purchase
import id.warung.monitor.feature.order.domain.PurchaseDailyTotal
import id.warung.monitor.feature.order.domain.PurchaseItem
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportPreset
import kotlin.test.assertEquals
import kotlin.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class PurchasesScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val now = Instant.parse("2026-12-30T02:00:00Z").toEpochMilliseconds()
    private val thisMonth = Instant.parse("2026-12-20T02:00:00Z").toEpochMilliseconds()

    private fun purchase(
        id: Long = 5L,
        supplier: String = "Toko Sinar",
        purchasedAt: Long = thisMonth,
        total: Long = 50_000L,
        paid: Long = 30_000L,
    ) = Purchase(
        id = id,
        uid = "purchase-$id",
        supplierName = supplier,
        supplierKey = "toko-sinar",
        purchasedAt = purchasedAt,
        itemsTotal = total,
        shippingIdr = 0,
        discountIdr = 0,
        totalIdr = total,
        paidIdr = paid,
        note = "",
        createdAt = purchasedAt,
        updatedAt = purchasedAt,
        updatedBy = "android-a",
        items = listOf(
            PurchaseItem(
                id = 1L,
                productId = "p1",
                name = "Gula pasir",
                unit = "kg",
                qtyMilli = 2_500L,
                unitPrice = 17_000L,
                subtotal = 42_500L,
                position = 0,
            ),
        ),
    )

    private fun report(
        count: Int = 2,
        spend: Long = 120_000L,
        paid: Long = 80_000L,
    ) = PurchaseReport(
        purchaseCount = count,
        totalSpend = spend,
        totalPaid = paid,
        outstanding = spend - paid,
        daily = listOf(PurchaseDailyTotal("2026-12-20", count, spend)),
    )

    @Test
    fun loading_uses_skeletons_and_empty_list_shows_first_purchase_action() {
        var addClicks = 0
        composeRule.setContent {
            PurchasesScreen(
                purchases = null,
                report = null,
                nowMillis = now,
                onAddPurchase = { addClicks += 1 },
            )
        }

        composeRule.onNodeWithTag("purchases-skeleton-0").assertExists()
        composeRule.onNodeWithTag("purchases-add").performClick()
        assertEquals(1, addClicks)
    }

    @Test
    fun empty_period_offers_the_current_month_shortcut() {
        var changed: ReportPeriodState? = null
        composeRule.setContent {
            PurchasesScreen(
                purchases = listOf(purchase(purchasedAt = Instant.parse("2025-01-01T02:00:00Z").toEpochMilliseconds())),
                report = report(count = 0, spend = 0, paid = 0),
                period = ReportPeriodState(preset = ReportPreset.Today),
                nowMillis = now,
                onPeriodChange = { changed = it },
            )
        }

        composeRule.onNodeWithTag("purchases-period-empty").assertExists()
        composeRule.onNodeWithTag("purchases-switch-month").performClick()
        assertEquals(ReportPreset.Month, changed?.preset)
    }

    @Test
    fun rows_summary_and_navigation_show_the_saved_purchase() {
        var opened: Long? = null
        var backClicks = 0
        composeRule.setContent {
            PurchasesScreen(
                purchases = listOf(purchase(id = 5L)),
                report = report(),
                nowMillis = now,
                onBack = { backClicks += 1 },
                onOpenPurchase = { opened = it },
            )
        }

        composeRule.onNodeWithTag("purchases-summary-total").assertExists()
        composeRule.onNodeWithText("2 pembelian").assertExists()
        composeRule.onNodeWithText("Toko Sinar").assertExists()
        composeRule.onNodeWithText("Sebagian").assertExists()
        composeRule.onNodeWithText("sisa Rp 20.000").assertExists()

        composeRule.onNodeWithTag("purchase-row-5").performClick()
        composeRule.onNodeWithTag("purchases-back").performClick()

        assertEquals(5L, opened)
        assertEquals(1, backClicks)
    }

    @Test
    fun error_banner_replaces_loading_and_retry_can_be_tapped() {
        var retries = 0
        composeRule.setContent {
            PurchasesScreen(
                purchases = null,
                report = null,
                loadError = "Database sedang sibuk",
                nowMillis = now,
                onRetry = { retries += 1 },
            )
        }

        composeRule.onNodeWithTag("purchases-error").assertExists()
        composeRule.onNodeWithText("Database sedang sibuk").assertExists()
        composeRule.onNodeWithText("Menghitung pembelian...").assertExists()
        composeRule.onNodeWithTag("purchases-skeleton-0").assertDoesNotExist()

        composeRule.onNodeWithTag("purchases-retry").performClick()

        assertEquals(1, retries)
    }

    @Test
    fun all_period_stops_at_today_like_the_rust_summary() {
        val tomorrow = Instant.parse("2026-12-31T02:00:00Z").toEpochMilliseconds()
        composeRule.setContent {
            PurchasesScreen(
                purchases = listOf(
                    purchase(id = 5L, purchasedAt = now),
                    purchase(id = 6L, purchasedAt = tomorrow),
                ),
                report = report(),
                period = ReportPeriodState(preset = ReportPreset.All),
                nowMillis = now,
            )
        }

        composeRule.onNodeWithTag("purchase-row-5").assertExists()
        composeRule.onNodeWithTag("purchase-row-6").assertDoesNotExist()
    }
}
