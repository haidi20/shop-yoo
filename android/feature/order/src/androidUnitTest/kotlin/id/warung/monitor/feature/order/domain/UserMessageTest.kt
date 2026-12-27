package id.warung.monitor.feature.order.domain

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one gate between a Throwable and the screen (M1-M11). */
class UserMessageTest {

    private val fallback = "Laporan gagal dihitung"

    /**
     * Stands in for the binding's InternalException: the helper must match on
     * the stable message prefix, not on the generated class.
     */
    private class InternalException(message: String) : Exception(message)

    private fun assertNoInternalDetail(text: String) {
        assertFalse(text, text.contains("uniffi", ignoreCase = true))
        assertFalse(text, text.contains(".so"))
        assertFalse(text, text.contains("Exception"))
    }

    @Test
    fun contract_version_mismatch_asks_for_a_restart() {
        val text = RuntimeException("UniFFI contract version mismatch: try cleaning")
            .toUserMessage(fallback)

        assertEquals(REPORT_RESTART_MESSAGE, text)
        assertNoInternalDetail(text)
    }

    @Test
    fun api_checksum_mismatch_asks_for_a_restart() {
        val text = RuntimeException("UniFFI API checksum mismatch: try cleaning")
            .toUserMessage(fallback)

        assertEquals(REPORT_RESTART_MESSAGE, text)
        assertNoInternalDetail(text)
    }

    @Test
    fun an_invalid_handle_is_a_load_failure() {
        val text = InternalException("UniffiHandleMap: Invalid handle").toUserMessage(fallback)

        assertEquals(REPORT_LOAD_FAILED_MESSAGE, text)
        assertNoInternalDetail(text)
    }

    @Test
    fun a_rust_panic_is_a_load_failure() {
        val text = InternalException("Rust panic").toUserMessage(fallback)

        assertEquals(REPORT_LOAD_FAILED_MESSAGE, text)
    }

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

    @Test
    fun an_already_mapped_report_failure_keeps_its_message() {
        assertEquals(
            "Data pesanan rusak",
            ReportFailure("Data pesanan rusak").toUserMessage(fallback),
        )
    }

    @Test
    fun an_already_mapped_transfer_failure_keeps_its_message() {
        assertEquals(
            "File rusak atau tidak lengkap",
            TransferFailure("File rusak atau tidak lengkap").toUserMessage(fallback),
        )
    }

    @Test
    fun an_unknown_error_falls_back() {
        assertEquals(fallback, IllegalStateException("boom").toUserMessage(fallback))
    }

    @Test
    fun cancellation_is_rethrown_not_mapped() {
        assertThrows(CancellationException::class.java) {
            CancellationException("dibatalkan").toUserMessage(fallback)
        }
    }

    @Test
    fun a_message_less_error_falls_back_instead_of_showing_null() {
        val text = RuntimeException().toUserMessage(fallback)

        assertEquals(fallback, text)
        assertFalse(text, text.contains("null"))
    }

    @Test
    fun matching_ignores_letter_case() {
        val text = RuntimeException("uniffi CONTRACT VERSION MISMATCH")
            .toUserMessage(fallback)

        assertEquals(REPORT_RESTART_MESSAGE, text)
        assertTrue(text.startsWith("Laporan tidak bisa dibuka"))
    }
}
