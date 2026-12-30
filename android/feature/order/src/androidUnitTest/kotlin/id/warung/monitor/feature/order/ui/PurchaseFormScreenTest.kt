package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import id.warung.monitor.feature.order.data.SupplierSuggestion
import id.warung.monitor.feature.order.domain.PurchaseDraft
import id.warung.monitor.feature.order.domain.PurchaseFormItem
import id.warung.monitor.feature.order.domain.PurchaseFormState
import id.warung.monitor.feature.order.domain.PurchasePaymentStatus
import id.warung.monitor.feature.order.domain.PurchasePriceSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class PurchaseFormScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val today = LocalDate(2026, 12, 30)
    private val now = Instant.parse("2026-12-30T02:00:00Z").toEpochMilliseconds()
    private val zone = TimeZone.of("Asia/Makassar")

    private fun item(
        productId: String = "p1",
        name: String = "Gula pasir",
        unit: String = "kg",
        qty: String = "2,5",
        price: String = "17000",
        source: PurchasePriceSource = PurchasePriceSource.Manual,
    ) = PurchaseFormItem(
        productId = productId,
        name = name,
        unit = unit,
        qtyText = qty,
        priceDigits = price,
        priceSource = source,
    )

    @Test
    fun saving_an_empty_form_reports_only_the_supplier_first() {
        var saved: PurchaseDraft? = null
        val initial = PurchaseFormState(purchasedDate = today)
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                nowMillis = now,
                onStateChange = { state = it },
                onBack = {},
                onSave = { saved = it },
            )
        }

        composeRule.onNodeWithTag("purchase-save").performScrollTo().performClick()

        composeRule.onNodeWithTag("purchase-supplier-error").assertExists()
        composeRule.onNodeWithTag("purchase-items-error").assertDoesNotExist()
        assertNull(saved)
    }

    @Test
    fun saving_a_valid_supplier_without_items_reports_the_items_error() {
        var saved: PurchaseDraft? = null
        val initial = PurchaseFormState(
            purchasedDate = today,
            supplierName = "Toko Sinar",
            supplierTouched = true,
        )
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                nowMillis = now,
                onStateChange = { state = it },
                onBack = {},
                onSave = { saved = it },
            )
        }

        composeRule.onNodeWithTag("purchase-save").performScrollTo().performClick()

        composeRule.onNodeWithTag("purchase-items-error").assertExists()
        composeRule.onNodeWithTag("purchase-supplier-error").assertDoesNotExist()
        assertNull(saved)
    }

    @Test
    fun saving_a_valid_purchase_emits_the_trimmed_draft_and_total() {
        var saved: PurchaseDraft? = null
        val initial = PurchaseFormState(
            purchasedDate = today,
            supplierName = "  Toko Sinar  ",
            items = listOf(item()),
            shippingDigits = "1000",
            discountDigits = "500",
            paidDigits = "20000",
        )
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                nowMillis = now,
                onStateChange = { state = it },
                onBack = {},
                onSave = { saved = it },
            )
        }

        composeRule.onNodeWithTag("purchase-save").performScrollTo().performClick()

        assertNotNull(saved)
        assertEquals("Toko Sinar", saved!!.supplierName)
        assertEquals(42_500L, saved!!.itemsTotal)
        assertEquals(43_000L, saved!!.total)
        assertEquals(20_000L, saved!!.paidIdr)
        assertEquals(
            today,
            Instant.fromEpochMilliseconds(saved!!.purchasedAt).toLocalDateTime(zone).date,
        )
    }

    @Test
    fun dirty_form_asks_before_discarding_and_cancel_keeps_editing() {
        var backs = 0
        val initial = PurchaseFormState(purchasedDate = today)
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                nowMillis = now,
                onStateChange = { state = it },
                onBack = { backs += 1 },
            )
        }

        composeRule.onNodeWithTag("purchase-supplier").performTextInput("Toko Sinar")
        composeRule.onNodeWithTag("purchase-form-back").performClick()
        composeRule.onNodeWithTag("purchase-discard-cancel").performClick()
        composeRule.onNodeWithTag("purchase-discard-confirm").assertDoesNotExist()
        composeRule.onNodeWithTag("purchase-form-back").performClick()
        composeRule.onNodeWithTag("purchase-discard-confirm").performClick()

        assertEquals(1, backs)
    }

    @Test
    fun clean_form_back_returns_without_a_confirmation_dialog() {
        var backs = 0
        val initial = PurchaseFormState(purchasedDate = today)
        composeRule.setContent {
            PurchaseFormScreen(
                state = initial,
                nowMillis = now,
                onStateChange = {},
                onBack = { backs += 1 },
            )
        }

        composeRule.onNodeWithTag("purchase-form-back").performClick()

        assertEquals(1, backs)
        composeRule.onNodeWithTag("purchase-discard-confirm").assertDoesNotExist()
    }

    @Test
    fun extra_sheet_updates_shipping_discount_and_note() {
        var latest = PurchaseFormState(purchasedDate = today)
        val initial = latest
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                nowMillis = now,
                onStateChange = {
                    state = it
                    latest = it
                },
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("purchase-extra-row").performScrollTo().performClick()
        composeRule.onNodeWithTag("purchase-extra-sheet").assertExists()
        composeRule.onNodeWithTag("purchase-shipping").performTextInput("1000")
        composeRule.onNodeWithTag("purchase-discount").performTextInput("500")
        composeRule.onNodeWithTag("purchase-note").performTextInput("Gula untuk warung")
        composeRule.onNodeWithTag("purchase-extra-done").performClick()

        assertEquals("1000", latest.shippingDigits)
        assertEquals("500", latest.discountDigits)
        assertEquals("Gula untuk warung", latest.note)
        composeRule.onNodeWithTag("purchase-extra-sheet").assertDoesNotExist()
    }

    @Test
    fun pay_all_uses_the_current_total_and_shows_paid_status() {
        var latest = PurchaseFormState(purchasedDate = today)
        val initial = PurchaseFormState(
            purchasedDate = today,
            supplierName = "Toko Sinar",
            items = listOf(item()),
            shippingDigits = "1000",
            discountDigits = "500",
        )
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                nowMillis = now,
                onStateChange = {
                    state = it
                    latest = it
                },
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("purchase-pay-all").performScrollTo().performClick()

        assertEquals("43000", latest.paidDigits)
        assertEquals(PurchasePaymentStatus.Paid, latest.status)
        composeRule.onNodeWithTag("purchase-status").assertExists()
    }

    @Test
    fun supplier_suggestion_chip_replaces_the_supplier_name() {
        val initial = PurchaseFormState(purchasedDate = today)
        var latest = initial
        composeRule.setContent {
            var state by remember { mutableStateOf(initial) }
            PurchaseFormScreen(
                state = state,
                initialState = initial,
                suppliers = listOf(SupplierSuggestion("Pasar Pagi", "pasar-pagi", 100L)),
                nowMillis = now,
                onStateChange = {
                    state = it
                    latest = it
                },
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("purchase-supplier").performTextInput("Pasar")
        composeRule.onNodeWithTag("purchase-supplier-suggestion-pasar-pagi").performClick()

        assertEquals("Pasar Pagi", latest.supplierName)
    }
}
