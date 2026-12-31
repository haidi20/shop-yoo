package id.warung.monitor.feature.order.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import id.warung.monitor.feature.order.data.copyImportTo
import id.warung.monitor.feature.order.domain.toUserMessage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * A SAF document the cashier chose for the export.
 *
 * The descriptor is opened in "wt" mode, the same mode the old launcher used,
 * and closed by [close] whether the engine finished or threw.
 */
private class SafExportTarget(
    private val context: Context,
    private val uri: Uri,
    override val displayName: String,
) : OrderExportTarget {

    private var descriptor: android.os.ParcelFileDescriptor? = null

    override fun open(): Long {
        val opened = context.contentResolver.openFileDescriptor(uri, "wt")
            ?: error("Lokasi simpan tidak bisa dibuka")
        descriptor = opened
        return opened.fd.toLong()
    }

    override fun close() {
        descriptor?.close()
        descriptor = null
    }
}

/**
 * Storage Access Framework pickers for the shared order shell.
 *
 * The state machine (preview, policy, progress, release) is in `commonMain`;
 * this class only turns two intents into callbacks and owns the temporary copy
 * an import reads before Rust opens it.
 */
class AndroidOrderTransferFiles(private val context: Context) : OrderTransferFiles {

    /** Cache copies written for imports, deleted when the sheet closes. */
    private val importCopies = AtomicInteger()

    @Composable
    override fun rememberExportPicker(
        mimeType: String,
        onPicked: (OrderExportTarget?) -> Unit,
        onError: (String) -> Unit,
    ): (suggestedName: String) -> Unit {
        // The contract fixes the MIME type when the launcher is created, so
        // the caller passes the chosen format and a format switch builds a
        // new launcher instead of saving with the previous type.
        val launcher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument(mimeType),
        ) { uri: Uri? ->
            onPicked(
                uri?.let {
                    SafExportTarget(
                        context = context,
                        uri = it,
                        displayName = it.displayName(context) ?: "data",
                    )
                },
            )
        }
        return { suggestedName -> launcher.launch(suggestedName) }
    }

    @Composable
    override fun rememberImportPicker(
        onPicked: (path: String, displayName: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit {
        val launcher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri: Uri? ->
            uri ?: return@rememberLauncherForActivityResult
            val cacheFile = File(context.cacheDir, "import-${importCopies.incrementAndGet()}.data")
            val result = runCatching {
                // A picked document is untrusted: stop at the same cap Rust
                // enforces, so a huge or endless provider stream cannot fill
                // the disk before the parser sees it.
                context.contentResolver.openInputStream(uri)?.use { input ->
                    copyImportTo(cacheFile, input)
                } ?: error("File tidak bisa dibaca")
            }
            result.fold(
                onSuccess = {
                    onPicked(
                        cacheFile.absolutePath,
                        uri.displayName(context) ?: "cadangan",
                    )
                },
                onFailure = { error ->
                    cacheFile.delete()
                    onError(error.toUserMessage("File tidak bisa dibaca"))
                },
            )
        }
        return { launcher.launch(arrayOf("*/*")) }
    }

    override fun deleteImportCopy(path: String) {
        File(path).delete()
    }
}

/**
 * Human file name of a SAF document.
 *
 * `lastPathSegment` returns provider ids such as `msf:1000000085` for some
 * providers, so the openable display name is read instead.
 */
private fun Uri.displayName(context: Context): String? {
    val name = runCatching {
        context.contentResolver.query(this, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
    }.getOrNull()
    return name ?: lastPathSegment?.substringAfterLast('/')
}
