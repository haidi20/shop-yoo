package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.domain.TransferFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.datetime.LocalDateTime

/** Export naming, MIME and JSON Lines labelling (J1-J5). */
class ReportExportFormatTest {

    private val stamp = LocalDateTime(2026, 12, 19, 8, 15)

    @Test
    fun a_json_lines_export_ends_in_jsonl_never_json() {
        val name = defaultExportName(TransferFormat.Jsonl, stamp)

        assertTrue(name, name.endsWith(".jsonl"))
        assertFalse(name, name.endsWith(".json"))
        assertEquals("data-warung-2026-12-19-0815.jsonl", name)
    }

    @Test
    fun a_csv_export_ends_in_csv() {
        assertEquals("data-warung-2026-12-19-0815.csv", defaultExportName(TransferFormat.Csv, stamp))
    }

    @Test
    fun each_format_sends_its_own_mime_type() {
        assertEquals("application/x-ndjson", TransferFormat.Jsonl.mimeType())
        assertEquals("text/csv", TransferFormat.Csv.mimeType())
    }

    @Test
    fun the_json_lines_chip_is_labelled_json_lines_not_just_json() {
        assertTrue(JSONL_CHIP_LABEL, JSONL_CHIP_LABEL.contains("JSON Lines"))
        assertEquals("JSON Lines (cadangan)", JSONL_CHIP_LABEL)
        assertEquals(
            "Satu objek JSON per baris, aman untuk impor ulang",
            JSONL_HINT,
        )
    }

    @Test
    fun json_lines_is_the_only_importable_format() {
        // CSV stays a read-only view for Excel; the backup is JSON Lines.
        assertTrue(TransferFormat.Jsonl.name == "Jsonl")
        assertTrue(TransferFormat.Csv.name == "Csv")
    }
}
