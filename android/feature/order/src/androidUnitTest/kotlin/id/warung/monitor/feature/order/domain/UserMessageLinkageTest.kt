package id.warung.monitor.feature.order.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The JVM-only half of [UserMessageTest].
 *
 * `LinkageError` and `ExceptionInInitializerError` exist on the JVM when a
 * native library fails to load; Kotlin/Native has no equivalent type (a bad
 * symbol aborts the process instead), so the shared test cannot cover them.
 */
class UserMessageLinkageTest {

    private val fallback = "Laporan gagal dihitung"

    @Test
    fun a_missing_library_never_names_the_library() {
        val text = UnsatisfiedLinkError("libcore_ffi.so not found").toUserMessage(fallback)

        assertEquals(REPORT_LOAD_FAILED_MESSAGE, text)
        assertFalse(text, text.contains("core_ffi"))
    }

    @Test
    fun a_failed_initializer_is_a_load_failure() {
        val text = ExceptionInInitializerError(RuntimeException("bad init"))
            .toUserMessage(fallback)

        assertEquals(REPORT_LOAD_FAILED_MESSAGE, text)
    }
}
