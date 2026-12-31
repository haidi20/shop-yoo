package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable

/**
 * A location the cashier picked for an export.
 *
 * Two shapes exist because the platforms differ. Android opens the SAF
 * document and hands back a descriptor, which the engine streams into and the
 * platform closes even when the engine throws. iOS hands out no descriptor,
 * so it returns [exportPath] instead and [publish] offers the finished file
 * afterwards. Either way Rust still decides every byte that travels.
 */
interface OrderExportTarget {

    /** Name shown in the "saved" message, e.g. `data-warung-2026-12-31-1015.csv`. */
    val displayName: String

    /** Opens the target for writing and returns its descriptor. */
    fun open(): Long

    /** Closes the stream; safe to call after a failed [open]. */
    fun close()

    /**
     * Local file the engine can write directly, when the platform cannot
     * hand a descriptor back to Rust.
     *
     * iOS has no SAF descriptor, so the picker saves into `tmp/` and the
     * engine writes that path; Android keeps the descriptor path and returns
     * null. When set, the shell ignores [open].
     */
    val exportPath: String?
        get() = null

    /**
     * Offers the finished file to the user.
     *
     * Called only after the engine succeeded. Android already wrote into the
     * document the cashier chose, so the default does nothing; iOS shows the
     * share sheet for the file it wrote.
     */
    fun publish() = Unit
}

/**
 * File pickers the shared order shell needs.
 *
 * Both pickers follow the same shape as the logo picker: a composable that
 * remembers the platform launcher and returns a click action. Android binds
 * SAF, iOS binds `UIDocumentPickerViewController`, and tests bind nothing.
 */
interface OrderTransferFiles {

    /**
     * Remembers the "save export as" launcher.
     *
     * The MIME type is a parameter because Android's `CreateDocument`
     * contract fixes it when the launcher is created: a different format
     * must build a new launcher, which recomposition with a new key does.
     * The returned action takes the suggested file name; [onPicked] receives
     * the chosen target, or null when the cashier cancelled. A platform that
     * cannot offer a target at all reports why through [onError].
     */
    @Composable
    fun rememberExportPicker(
        mimeType: String,
        onPicked: (OrderExportTarget?) -> Unit,
        onError: (String) -> Unit = {},
    ): (suggestedName: String) -> Unit = { onPicked(null) }

    /**
     * Remembers the "open backup file" launcher.
     *
     * The returned action opens the picker; [onPicked] receives a local path
     * the engine can open plus the display name, and [onError] explains a
     * cancelled copy or an unreadable document.
     */
    @Composable
    fun rememberImportPicker(
        onPicked: (path: String, displayName: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit = { }

    /**
     * Deletes the cache copy written for an import.
     *
     * The shell calls it when the sheet closes and after the bytes were
     * written to Room; a missing file is not an error.
     */
    fun deleteImportCopy(path: String) = Unit

    companion object {
        /** Used by tests and platforms without a document picker. */
        val None: OrderTransferFiles = object : OrderTransferFiles {}
    }
}

/** Platform pickers of the shared order shell; defaults to no pickers. */
val LocalOrderTransferFiles = androidx.compose.runtime.staticCompositionLocalOf<OrderTransferFiles> {
    OrderTransferFiles.None
}
