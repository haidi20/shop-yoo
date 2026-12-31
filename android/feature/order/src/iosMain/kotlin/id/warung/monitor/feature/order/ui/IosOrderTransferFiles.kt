package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import id.warung.monitor.feature.order.data.MAX_IMPORT_BYTES
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.darwin.NSObject

/**
 * iOS document pickers for the shared order shell.
 *
 * iOS has no Storage Access Framework and no descriptor the Rust engine can
 * write, so the save flow is inverted: the shell writes into `tmp/` through
 * [OrderExportTarget.exportPath], and [IosExportTarget.publish] then opens the
 * system document picker so the cashier chooses where to save the finished
 * file. The temporary copy is removed after the picker succeeds or cancels.
 * Import copies live in `tmp/` too and are deleted once Rust is done.
 */
class IosOrderTransferFiles : OrderTransferFiles {

    @Composable
    override fun rememberExportPicker(
        mimeType: String,
        onPicked: (OrderExportTarget?) -> Unit,
        onError: (String) -> Unit,
    ): (suggestedName: String) -> Unit = { suggestedName ->
        // No picker is shown up front: the file has to exist before iOS can
        // export it. Rust writes it under `tmp/`, then `publish` presents the
        // system document picker for the completed file.
        onPicked(IosExportTarget(suggestedName))
    }

    @Composable
    override fun rememberImportPicker(
        onPicked: (path: String, displayName: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit {
        val handler = remember { ImportHandler() }
        handler.onPicked = onPicked
        handler.onError = onError
        return { handler.pick() }
    }

    override fun deleteImportCopy(path: String) {
        deleteTemporaryFile(path)
    }
}

/**
 * A file the engine writes under `tmp/`, then offered through Files.
 *
 * The name is the one the shell suggested; the directory segment keeps two
 * exports of the same minute from overwriting each other.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosExportTarget(private val suggestedName: String) : OrderExportTarget {

    private val file = Path(
        NSTemporaryDirectory(),
        "export-${NSUUID().UUIDString.take(8)}-${suggestedName.toSafeName()}",
    )
    private val pickerDelegate = ExportPickerDelegate(::remove)

    override val displayName: String get() = suggestedName

    override val exportPath: String get() = file.toString()

    /** iOS never hands Rust a descriptor; only [exportPath] is used. */
    override fun open(): Long = error("Ekspor iOS memakai berkas, bukan deskriptor")

    override fun close() = Unit

    override fun publish() {
        val controller = topViewController() ?: run {
            remove()
            error("Pilih lokasi berkas tidak bisa dibuka")
        }
        pickerDelegate.present(from = controller, path = file.toString())
    }

    /** Deletes the finished export; a missing file is not an error. */
    internal fun remove() {
        deleteTemporaryFile(file.toString())
    }
}

/**
 * Keeps the export delegate alive while the document picker is on screen.
 *
 * UIKit holds its delegate weakly, so the handler is retained in
 * [activeExportDelegates] until the picker reports a save or cancel. The
 * picker is created only after Rust has finished writing; `asCopy = true`
 * lets iOS copy the file to Files before [onFinished] deletes the `tmp/` copy.
 */
@OptIn(ExperimentalForeignApi::class)
private class ExportPickerDelegate(
    private val onFinished: () -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol {

    fun present(from: UIViewController, path: String) {
        val picker = UIDocumentPickerViewController(
            forExportingURLs = listOf(NSURL.fileURLWithPath(path)),
            asCopy = true,
        )
        picker.delegate = this
        activeExportDelegates += this
        from.presentViewController(picker, animated = true, completion = null)
    }

    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) = finish()

    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentAtURL: NSURL,
    ) = finish()

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = finish()

    private fun finish() {
        activeExportDelegates -= this
        onFinished()
    }
}

private val activeExportDelegates = mutableSetOf<ExportPickerDelegate>()

/** Deletes one private temporary file; an already missing file is not an error. */
internal fun deleteTemporaryFile(path: String) {
    runCatching { SystemFileSystem.delete(Path(path)) }
}

/** Strips path separators so a suggested name cannot escape `tmp/`. */
private fun String.toSafeName(): String =
    replace('/', '-').replace('\\', '-').ifBlank { "data" }.take(80)

/**
 * Copies the picked document into `tmp/` with the parser's 2 GiB cap.
 *
 * The picker hands a security-scoped URL; it is opened once, streamed into a
 * private copy, and released immediately so the provider does not keep the
 * file open while Rust parses it.
 */
private class ImportHandler : NSObject(), UIDocumentPickerDelegateProtocol {

    var onPicked: ((path: String, displayName: String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    fun pick() {
        val controller = topViewController() ?: return
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf(
                platform.UniformTypeIdentifiers.UTTypeJSON,
                platform.UniformTypeIdentifiers.UTTypeCommaSeparatedText,
                platform.UniformTypeIdentifiers.UTTypePlainText,
            ),
            asCopy = true,
        )
        picker.delegate = this
        controller.presentViewController(picker, animated = true, completion = null)
    }

    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
        if (url == null) {
            onError?.invoke("File tidak bisa dibaca")
            return
        }
        val name = url.lastPathComponent ?: "cadangan"
        val copy = Path(NSTemporaryDirectory(), "import-${NSUUID().UUIDString}.data")
        val result = runCatching {
            val source = url.path ?: error("File tidak bisa dibaca")
            val size = SystemFileSystem.metadataOrNull(Path(source))?.size ?: 0L
            if (size > MAX_IMPORT_BYTES) error("File terlalu besar (maksimal 2 GB)")
            SystemFileSystem.source(Path(source)).buffered().use { input ->
                SystemFileSystem.sink(copy).buffered().use { output ->
                    output.write(input.readByteArray())
                }
            }
        }
        result.fold(
            onSuccess = { onPicked?.invoke(copy.toString(), name) },
            onFailure = { error ->
                deleteTemporaryFile(copy.toString())
                onError?.invoke(error.message ?: "File tidak bisa dibaca")
            },
        )
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = Unit
}
