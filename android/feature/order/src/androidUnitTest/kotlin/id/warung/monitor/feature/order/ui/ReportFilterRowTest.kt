package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import id.warung.monitor.feature.order.domain.ReportPreset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The period chips of the Report screen: one tap, one change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class ReportFilterRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun screen(
        state: ReportPeriodState,
        onChange: (ReportPeriodState) -> Unit,
    ) {
        composeRule.setContent {
            ReportScreen(
                transactions = null,
                products = null,
                transactionsPeriod = state,
                productsPeriod = state,
                onBack = {},
                onTransactionsPeriodChange = onChange,
            )
        }
    }

    @Test
    fun tapping_another_preset_reports_it_once() {
        val changes = mutableListOf<ReportPeriodState>()
        screen(ReportPeriodState()) { changes += it }

        composeRule.onNodeWithTag("report-transactions-filter-Week").performClick()

        assertEquals(listOf(ReportPeriodState(preset = ReportPreset.Week)), changes)
    }

    @Test
    fun re_tapping_the_active_preset_does_not_reload_the_report() {
        val changes = mutableListOf<ReportPeriodState>()
        screen(ReportPeriodState(preset = ReportPreset.Today)) { changes += it }

        composeRule.onNodeWithTag("report-transactions-filter-Today")
            .assertIsSelected()
            .performClick()

        assertEquals(emptyList<ReportPeriodState>(), changes)
    }
}
