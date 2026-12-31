package id.warung.monitor.feature.order.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.write
import platform.Foundation.NSTemporaryDirectory

/**
 * The save-sheet target agrees to write only under `tmp/`.
 *
 * The suggested name comes from the shared shell; a slash in it must not let
 * the Rust engine create a file outside the temporary directory.
 */
@OptIn(ExperimentalForeignApi::class)
class IosExportTargetTest {

    @Test
    fun the_export_path_keeps_the_suggested_name_inside_tmp() {
        val target = IosExportTarget("data-warung-2026-12-31-1015.csv")
        assertEquals("data-warung-2026-12-31-1015.csv", target.displayName)
        val path = target.exportPath
        assertTrue(path.startsWith(NSTemporaryDirectory()), path)
        assertTrue(path.endsWith("data-warung-2026-12-31-1015.csv"), path)
    }

    @Test
    fun separators_in_the_suggested_name_cannot_escape_tmp() {
        val target = IosExportTarget("../../etc/passwd")
        val path = target.exportPath
        assertTrue(path.startsWith(NSTemporaryDirectory()), path)
        val name = path.removePrefix(NSTemporaryDirectory())
        assertTrue(!name.contains('/'), name)
        assertTrue(name.startsWith("export-"), name)
    }

    @Test
    fun a_blank_suggested_name_still_produces_a_file_name() {
        val target = IosExportTarget("   ")
        val path = target.exportPath
        assertTrue(path.startsWith(NSTemporaryDirectory()), path)
        assertTrue(path.removePrefix(NSTemporaryDirectory()).startsWith("export-"), path)
    }

    @Test
    fun open_is_not_used_on_ios() {
        assertFailsWith<IllegalStateException> { IosExportTarget("x.csv").open() }
    }

    @Test
    fun remove_deletes_the_written_export_and_ignores_a_missing_file() {
        val target = IosExportTarget("cadangan.jsonl")
        val path = Path(target.exportPath)
        SystemFileSystem.sink(path).buffered().use { it.write("{}\n".encodeToByteArray()) }
        assertTrue(SystemFileSystem.metadataOrNull(path) != null)

        target.remove()

        assertTrue(SystemFileSystem.metadataOrNull(path) == null)
        target.remove()
    }
}
