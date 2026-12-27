package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of the import/export sheets: state machine and formatting. */
class ReportTransferStateTest {

    private fun preview(
        insert: Int = 2,
        update: Int = 0,
        skip: Int = 0,
        error: Int = 0,
    ) = TransferPreview(
        counts = TransferCounts(insert = insert, update = update, skip = skip, error = error),
        orders = insert + update,
        items = 0,
        catalog = 0,
        paymentMethods = 0,
        hasStore = false,
        errors = emptyList(),
        errorsTruncated = false,
        version = 1,
        dbSchema = 17,
        appVersion = "0.2.10",
        exportedAt = "2026-12-19T08:00:00Z",
    )

    private fun state(
        preview: TransferPreview = preview(),
        policy: TransferConflictPolicy = TransferConflictPolicy.SkipExisting,
        confirmText: String = "",
        policyBusy: Boolean = false,
    ) = ImportUiState.Preview(
        fileName = "data-warung.jsonl",
        preview = preview,
        policy = policy,
        confirmText = confirmText,
        policyBusy = policyBusy,
    )

    @Test
    fun a_valid_preview_can_start() {
        assertTrue(state().canImport())
    }

    @Test
    fun rejected_lines_block_the_import() {
        assertFalse(state(preview = preview(error = 3)).canImport())
    }

    @Test
    fun nothing_to_write_blocks_the_import() {
        assertFalse(state(preview = preview(insert = 0, skip = 4)).canImport())
    }

    @Test
    fun replace_all_needs_the_confirmation_word() {
        val replace = TransferConflictPolicy.ReplaceAll
        assertFalse(state(policy = replace).canImport())
        assertFalse(state(policy = replace, confirmText = "ganti").canImport())
        assertTrue(state(policy = replace, confirmText = REPLACE_ALL_CONFIRMATION).canImport())
    }

    @Test
    fun a_busy_policy_keeps_the_last_counts_on_screen() {
        val busy = state(policy = TransferConflictPolicy.ReplaceAll, policyBusy = true)
        assertEquals(2, busy.preview.counts.insert)
        assertEquals(TransferConflictPolicy.ReplaceAll, busy.policy)
    }

    @Test
    fun counts_use_indonesian_grouping() {
        assertEquals("12.345", formatCount(12_345))
        assertEquals("1.234.567", formatCount(1_234_567))
        assertEquals("7", formatCount(7))
    }

    @Test
    fun bytes_are_scaled_and_rounded() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("2 KB", formatBytes(2_048))
        assertEquals("1,4 MB", formatBytes(1_500_000))
    }

    @Test
    fun the_summary_line_names_every_tally() {
        val text = summaryText(TransferSummary(insert = 3, update = 1, skip = 2, error = 0))
        assertTrue(text, text.startsWith("3 baru"))
        assertTrue(text, text.contains("1 diperbarui"))
        assertTrue(text, text.contains("2 dilewati"))
    }

    @Test
    fun no_indicator_before_half_a_second() {
        val feedback = transferFeedback(elapsedMillis = 499)
        assertFalse(feedback.showIndicator)
        assertFalse(feedback.showDetailedProgress)
        assertFalse(feedback.showCancel)
    }

    @Test
    fun indicator_appears_after_half_a_second() {
        val feedback = transferFeedback(elapsedMillis = 500)
        assertTrue(feedback.showIndicator)
    }

    @Test
    fun detailed_progress_is_mandatory_after_three_seconds() {
        val feedback = transferFeedback(elapsedMillis = 3_000)
        assertTrue(feedback.showDetailedProgress)
        assertTrue(feedback.showCancel)
    }

    @Test
    fun known_total_upgrades_to_determinate_progress_immediately() {
        val feedback = transferFeedback(elapsedMillis = 600, fraction = 0.25f)
        assertTrue(feedback.showDetailedProgress)
        assertEquals(0.25f, feedback.fraction)
        // Without a total the export keeps the plain spinner until 3 s.
        assertFalse(transferFeedback(elapsedMillis = 600).showDetailedProgress)
    }

    @Test
    fun cancel_is_hidden_when_the_operation_cannot_be_cancelled() {
        assertFalse(transferFeedback(elapsedMillis = 11_000, cancelAvailable = false).showCancel)
    }

    @Test
    fun import_fraction_is_clamped_and_zero_planned_is_unknown() {
        assertEquals(
            0.5f,
            ImportUiState.Importing(written = 50, lastLine = 3, insert = 2, replace = 1, planned = 100)
                .fraction,
        )
        assertEquals(
            1f,
            ImportUiState.Importing(written = 120, lastLine = 9, insert = 1, replace = 0, planned = 100)
                .fraction,
        )
        assertEquals(
            null,
            ImportUiState.Importing(written = 5, lastLine = 1, insert = 1, replace = 0).fraction,
        )
    }

    @Test
    fun import_progress_text_shows_written_over_planned() {
        val text = importProgressText(
            ImportUiState.Importing(written = 1_234, lastLine = 40, insert = 1_000, replace = 234, planned = 4_800),
        )
        assertEquals("1.234 dari 4.800 baris", text)
        assertEquals(
            "7 baris",
            importProgressText(ImportUiState.Importing(written = 7, lastLine = 1, insert = 7, replace = 0)),
        )
    }
}
