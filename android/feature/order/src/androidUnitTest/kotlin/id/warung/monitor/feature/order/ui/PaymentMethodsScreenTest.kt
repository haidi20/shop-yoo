package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import id.warung.monitor.feature.order.domain.PaymentMethod
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Payment method CRUD page: list, add, edit, delete with confirmation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class PaymentMethodsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val methods = listOf(
        PaymentMethod(id = "qris", name = "QRIS"),
        PaymentMethod(id = "cash", name = "COD / Tunai"),
    )

    @Test
    fun an_empty_list_shows_the_hint() {
        composeRule.setContent { PaymentMethodsScreen(methods = emptyList()) }

        composeRule.onNodeWithText(
            "Belum ada metode pembayaran.\nKetuk + untuk menambah.",
        ).assertIsDisplayed()
    }

    @Test
    fun rows_show_the_saved_methods() {
        composeRule.setContent { PaymentMethodsScreen(methods = methods) }

        composeRule.onNodeWithTag("payment-row-qris").assertIsDisplayed()
        composeRule.onNodeWithTag("payment-row-cash").assertIsDisplayed()
        composeRule.onNodeWithText("2 metode").assertIsDisplayed()
    }

    @Test
    fun editing_a_row_reports_the_same_id_with_the_new_name() {
        var saved: PaymentMethod? = null
        composeRule.setContent {
            PaymentMethodsScreen(methods = methods, onSave = { saved = it })
        }

        composeRule.onNodeWithTag("payment-edit-cash").performClick()
        composeRule.onNodeWithTag("payment-form-name")
            .performTextReplacement("COD / Tunai - BCA")
        composeRule.onNodeWithTag("payment-form-save").performClick()

        assertEquals("cash", saved?.id)
        assertEquals("COD / Tunai - BCA", saved?.name)
    }

    @Test
    fun adding_a_method_creates_a_new_id() {
        var saved: PaymentMethod? = null
        composeRule.setContent {
            PaymentMethodsScreen(methods = methods, onSave = { saved = it })
        }

        composeRule.onNodeWithTag("payment-add").performClick()
        composeRule.onNodeWithTag("payment-form-name").performTextInput("DANA")
        composeRule.onNodeWithTag("payment-form-save").performClick()

        assertEquals("DANA", saved?.name)
        assertEquals(true, saved?.id?.startsWith("pay_"))
    }

    @Test
    fun save_stays_disabled_without_a_name() {
        composeRule.setContent { PaymentMethodsScreen(methods = methods) }

        composeRule.onNodeWithTag("payment-add").performClick()

        composeRule.onNodeWithTag("payment-form-save").assertIsNotEnabled()
    }

    @Test
    fun delete_asks_for_confirmation_before_reporting_the_id() {
        var deleted: String? = null
        composeRule.setContent {
            PaymentMethodsScreen(methods = methods, onDelete = { deleted = it })
        }

        composeRule.onNodeWithTag("payment-delete-qris").performClick()
        assertEquals(null, deleted)
        composeRule.onNodeWithText("Hapus metode?").assertExists()

        composeRule.onNodeWithTag("payment-delete-confirm").performClick()

        assertEquals("qris", deleted)
    }

    @Test
    fun back_button_navigates_away() {
        var back = 0
        composeRule.setContent {
            PaymentMethodsScreen(methods = methods, onBack = { back += 1 })
        }

        composeRule.onNodeWithTag("payment-back").performClick()

        assertEquals(1, back)
    }
}
