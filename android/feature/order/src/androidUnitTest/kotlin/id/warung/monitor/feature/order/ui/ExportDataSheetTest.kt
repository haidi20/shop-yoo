package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import id.warung.monitor.feature.order.domain.TransferFormat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class ExportDataSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun saving_export_offers_an_active_cancel_button() {
        var cancelled = 0
        composeRule.setContent {
            ExportDataSheet(
                state = ExportSheetState.Saving,
                format = TransferFormat.Csv,
                scope = TransferExportScope(),
                onFormatChange = {},
                onScopeChange = {},
                onPickLocation = {},
                onCancel = { cancelled += 1 },
                onDismiss = {},
                colors = DarkOrderColors,
            )
        }

        composeRule.onNodeWithTag("export-cancel").performClick()

        assertEquals(1, cancelled)
    }

    @Test
    fun a_cancelled_export_is_not_reported_as_a_failure() {
        composeRule.setContent {
            ExportDataSheet(
                state = ExportSheetState.Cancelled,
                format = TransferFormat.Jsonl,
                scope = TransferExportScope(),
                onFormatChange = {},
                onScopeChange = {},
                onPickLocation = {},
                onCancel = {},
                onDismiss = {},
                colors = DarkOrderColors,
            )
        }

        composeRule.onNodeWithTag("export-cancelled").assertExists()
    }
}
