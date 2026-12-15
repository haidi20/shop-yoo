package id.warung.monitor.feature.order.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import id.warung.monitor.feature.order.data.LogoImage
import java.io.File

/** Launchers that load a store logo from the gallery or the camera. */
class LogoPickerActions(
    val pickGallery: () -> Unit,
    val takePhoto: () -> Unit,
)

/**
 * Wires the gallery and camera intents for the store logo.
 *
 * [onPicked] receives the downscaled PNG. The camera writes into
 * `cache/logos` through the FileProvider declared for receipts, and the
 * temporary file is deleted after it is read, whatever the result.
 */
@Composable
fun rememberLogoPickerActions(onPicked: (ByteArray) -> Unit): LogoPickerActions {
    val context = LocalContext.current
    fun applyPicked(uri: Uri) {
        LogoImage.loadPng(context, uri)?.let(onPicked)
    }
    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        uri?.let(::applyPicked)
    }
    var cameraTarget by remember { mutableStateOf<File?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { captured ->
        val file = cameraTarget
        cameraTarget = null
        if (captured && file != null) {
            applyPicked(
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
            )
        }
        file?.delete()
    }
    return LogoPickerActions(
        pickGallery = {
            galleryPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        takePhoto = {
            val dir = File(context.cacheDir, "logos").apply { mkdirs() }
            val file = File(dir, "logo_${System.currentTimeMillis()}.jpg")
            cameraTarget = file
            cameraLauncher.launch(
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
            )
        },
    )
}
