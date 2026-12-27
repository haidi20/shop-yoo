package id.warung.monitor.feature.order.domain

import kotlinx.coroutines.CancellationException

/**
 * One gate between a [Throwable] and the screen.
 *
 * The UI never shows [Throwable.message] directly: exceptions from the
 * generated UniFFI binding are technical English text that names internal
 * libraries, and a shop user cannot act on them. Everything unknown becomes
 * the caller's [fallback].
 */

/** Shown when the Kotlin binding and the native library come from different builds. */
const val REPORT_RESTART_MESSAGE: String =
    "Laporan tidak bisa dibuka. Restart aplikasi lalu coba lagi; bila tetap, instal ulang aplikasi."

/** Shown when the native library itself could not be loaded or crashed. */
const val REPORT_LOAD_FAILED_MESSAGE: String = "Layanan laporan gagal dimuat. Restart aplikasi."

/**
 * Stable prefixes of the generated binding messages.
 *
 * The full sentences come from generated code and may change when UniFFI is
 * upgraded, so only these prefixes are matched (case-insensitive).
 */
private const val CONTRACT_VERSION_MISMATCH = "UniFFI contract version mismatch"
private const val API_CHECKSUM_MISMATCH = "UniFFI API checksum mismatch"
private const val HANDLE_MAP = "UniffiHandleMap"
private const val RUST_PANIC = "Rust panic"

/**
 * Message safe to show for this error.
 *
 * Already-mapped [ReportFailure]/[TransferFailure] keep their message; binding
 * mismatches ask for a restart; a broken native library is reported as such;
 * anything else falls back. [CancellationException] is rethrown untouched.
 */
fun Throwable.toUserMessage(fallback: String): String {
    if (this is CancellationException) throw this
    val text = message.orEmpty()
    return when {
        this is ReportFailure || this is TransferFailure -> message ?: fallback
        isLinkageFailure() -> REPORT_LOAD_FAILED_MESSAGE
        text.contains(CONTRACT_VERSION_MISMATCH, ignoreCase = true) ||
            text.contains(API_CHECKSUM_MISMATCH, ignoreCase = true) -> REPORT_RESTART_MESSAGE
        text.contains(HANDLE_MAP, ignoreCase = true) ||
            text.contains(RUST_PANIC, ignoreCase = true) -> REPORT_LOAD_FAILED_MESSAGE
        else -> fallback
    }
}

internal expect fun Throwable.isLinkageFailure(): Boolean
