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
    ) = ImportUiState.Preview(
        fileName = "data-warung.jsonl",
        preview = preview,
        policy = policy,
        confirmText = confirmText,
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
}
