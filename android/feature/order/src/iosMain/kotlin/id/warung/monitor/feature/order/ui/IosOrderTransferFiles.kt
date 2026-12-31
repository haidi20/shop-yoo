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
import platform.darwin.NSObject

/**
 * iOS document pickers for the shared order shell.
 *
 * `UIDocumentPickerViewController` is delegate-driven and has to stay alive
 * while the picker is presented, so the delegate is remembered per picker.
 * Import copies live in `tmp/` and are deleted by [deleteImportCopy] once
 * Rust is done with them.
 */
class IosOrderTransferFiles : OrderTransferFiles {

    @Composable
    override fun rememberExportPicker(
        mimeType: String,
        onPicked: (OrderExportTarget?) -> Unit,
        onError: (String) -> Unit,
    ): (suggestedName: String) -> Unit = {
        // The engine streams into a POSIX descriptor, which a document
        // picker on iOS does not hand out. The LAN sender (menu Kirim) is the
        // supported way to move a backup off an iPhone.
        onPicked(null)
        onError("Ekspor berkas belum tersedia di iOS. Gunakan Kirim lewat Wi-Fi.")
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
        runCatching { SystemFileSystem.delete(Path(path)) }
    }
}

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
                runCatching { SystemFileSystem.delete(copy) }
                onError?.invoke(error.message ?: "File tidak bisa dibaca")
            },
        )
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = Unit
}
