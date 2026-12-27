package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.runtime.mutableStateOf
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.REPORT_LOAD_FAILED_MESSAGE
import id.warung.monitor.feature.order.domain.REPORT_RESTART_MESSAGE
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.TransactionReport
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the Report screen and import sheet show for a failure (R1-R4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class ReportErrorTextTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val emptyTransactions = TransactionReport(0, 0, 0, emptyList(), emptyList())
    private val emptyProducts = ProductReport(0, 0, 0, emptyList())

    private fun screen(loadState: ReportLoadState) {
        composeRule.setContent {
            ReportScreen(
                transactions = null,
                products = null,
                transactionsPeriod = ReportPeriodState(),
                productsPeriod = ReportPeriodState(),
                loadState = loadState,
                onBack = {},
            )
        }
    }

    private fun assertNoInternalText() {
        composeRule.onAllNodesWithText("uniffi", substring = true, ignoreCase = true)
            .assertCountEquals(0)
        composeRule.onAllNodesWithText(".so", substring = true).assertCountEquals(0)
    }

    @Test
    fun a_report_failure_shows_its_friendly_text_and_a_retry() {
        screen(ReportLoadState.Failed(REPORT_RESTART_MESSAGE))

        composeRule.onNodeWithText(REPORT_RESTART_MESSAGE).assertExists()
        composeRule.onNodeWithTag("report-retry").assertExists()
        assertNoInternalText()
    }

    @Test
    fun no_mapped_message_leaks_the_binding_name() {
        val messages = listOf(
            REPORT_RESTART_MESSAGE,
            REPORT_LOAD_FAILED_MESSAGE,
            "Perbarui aplikasi",
            "Data sedang dipakai, coba lagi",
            "Data pesanan rusak",
        )
        val state = mutableStateOf(ReportLoadState.Failed(messages.first()))
        composeRule.setContent {
            ReportScreen(
                transactions = null,
                products = null,
                transactionsPeriod = ReportPeriodState(),
                productsPeriod = ReportPeriodState(),
                loadState = state.value,
                onBack = {},
            )
        }
        messages.forEach { message ->
            composeRule.runOnUiThread { state.value = ReportLoadState.Failed(message) }
            composeRule.waitForIdle()
            assertNoInternalText()
        }
    }

    @Test
    fun the_import_sheet_shows_a_friendly_failure() {
        composeRule.setContent {
            ImportDataSheet(
                state = ImportUiState.Failed(REPORT_LOAD_FAILED_MESSAGE),
                onPickFile = {},
                onPolicyChange = {},
                onConfirmTextChange = {},
                onStart = {},
                onCancel = {},
                onDismiss = {},
                colors = DarkOrderColors,
            )
        }

        composeRule.onNodeWithTag("import-failed").assertExists()
        composeRule.onNodeWithText(REPORT_LOAD_FAILED_MESSAGE).assertExists()
        assertNoInternalText()
    }

    @Test
    fun a_real_database_failure_keeps_its_own_wording() {
        screen(ReportLoadState.Failed(ReportFailure("Data pesanan rusak").message.orEmpty()))

        composeRule.onNodeWithText("Data pesanan rusak").assertExists()
        assertNoInternalText()
    }

    @Test
    fun an_unavailable_report_names_the_reason_without_a_retry() {
        screen(ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON))

        composeRule.onNodeWithText(REPORT_UNAVAILABLE_TITLE).assertExists()
        composeRule.onNodeWithText(REPORT_NO_ENGINE_REASON).assertExists()
        composeRule.onAllNodesWithText("Coba lagi").assertCountEquals(0)
    }

    @Test
    fun an_empty_ready_report_never_says_unavailable() {
        screen(
            ReportLoadState.Ready(
                id.warung.monitor.feature.order.domain.ReportResult(
                    transactions = emptyTransactions,
                    products = emptyProducts,
                    scannedOrders = 0,
                ),
            ),
        )

        composeRule.onAllNodesWithText("tidak tersedia", substring = true).assertCountEquals(0)
        composeRule.onNodeWithTag("report-load-banner").assertDoesNotExist()
    }

    @Test
    fun a_refresh_keeps_the_last_report_and_shows_a_thin_progress_line() {
        val last = id.warung.monitor.feature.order.domain.ReportResult(
            transactions = emptyTransactions.copy(orderCount = 3),
            products = emptyProducts,
            scannedOrders = 3,
        )
        composeRule.setContent {
            ReportScreen(
                transactions = last.transactions,
                products = last.products,
                transactionsPeriod = ReportPeriodState(),
                productsPeriod = ReportPeriodState(),
                loadState = ReportLoadState.Refreshing(last),
                onBack = {},
            )
        }

        composeRule.onNodeWithTag("report-refreshing").assertExists()
        composeRule.onNodeWithText("Menghitung laporan...").assertDoesNotExist()
        composeRule.onNodeWithTag("report-load-banner").assertDoesNotExist()
        composeRule.onNodeWithText("3").assertExists()
    }

    @Test
    fun a_refresh_state_still_exposes_the_last_result() {
        val last = id.warung.monitor.feature.order.domain.ReportResult(
            transactions = emptyTransactions,
            products = emptyProducts,
            scannedOrders = 0,
        )

        assertEquals(last, ReportLoadState.Refreshing(last).resultOrNull)
        assertEquals(null, (ReportLoadState.Loading as ReportLoadState).resultOrNull)
    }

    @Test
    fun a_finished_import_is_clearly_marked_and_offers_to_open_the_report() {
        var dismissed = false
        composeRule.setContent {
            ImportDataSheet(
                state = ImportUiState.Done(
                    id.warung.monitor.feature.order.domain.TransferSummary(insert = 5, update = 2),
                ),
                onPickFile = {},
                onPolicyChange = {},
                onConfirmTextChange = {},
                onStart = {},
                onCancel = {},
                onDismiss = { dismissed = true },
                colors = DarkOrderColors,
            )
        }

        composeRule.onNodeWithTag("import-done").assertExists()
        composeRule.onNodeWithText("Import selesai ✓").assertExists()
        composeRule.onNodeWithText("5 baru · 2 diperbarui · 0 dilewati · 0 error").assertExists()
        composeRule.onNodeWithTag("import-done-close").performClick()
        composeRule.waitForIdle()
        assertEquals(true, dismissed)
    }
}
