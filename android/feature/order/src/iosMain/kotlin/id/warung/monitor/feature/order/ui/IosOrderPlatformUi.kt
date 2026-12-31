package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.buildOrderText
import id.warung.monitor.feature.order.data.OrderMapper
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.write
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIAlertController
import platform.UIKit.UIAlertControllerStyleAlert
import platform.UIKit.UIApplication
import platform.UIKit.UITextField
import platform.UIKit.UIViewController

/**
 * iOS implementation of the shared order UI seams.
 *
 * The receipt is shared as the same text the Android renderer draws, because
 * the PNG renderer is `androidMain` only and a heavy Core Graphics port was
 * not part of Tahap 3. Everything else that Android does natively (contact
 * picker, logo picker) explains itself through an alert instead of failing
 * silently.
 */
class IosOrderPlatformUi : OrderPlatformUi {

    override fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings) {
        shareReceipt(buildOrderText(OrderMapper.toReceiptState(saved, store), store))
    }

    override fun shareOrder(
        state: id.warung.monitor.feature.order.domain.CreateOrderUiState,
        store: StoreSettings,
    ): Boolean = shareReceipt(buildOrderText(state, store))

    override fun showMessage(message: String) {
        alert(message)
    }

    @Composable
    override fun rememberContactPicker(
        onPicked: (name: String, phone: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit = {
        onError("Pemilih kontak belum tersedia di iOS. Isi nama dan no HP manual.")
    }

    @Composable
    override fun rememberLogoPicker(onPicked: (ByteArray) -> Unit): LogoPickerActions =
        LogoPickerActions(
            pickGallery = {
                alert("Pemilih logo belum tersedia di iOS. Logo dari Android ikut tersalin.")
            },
            takePhoto = {
                alert("Kamera logo belum tersedia di iOS. Logo dari Android ikut tersalin.")
            },
        )

    @Composable
    override fun LanTransferRoute(args: LanTransferRouteArgs) {
        LanTransferRoute(
            repository = args.repository,
            dbPath = args.dbPath,
            exportRequest = args.exportRequest,
            deviceId = args.deviceId,
            storeName = args.storeName,
            appVersion = args.appVersion,
            darkTheme = args.darkTheme,
            onBack = args.onBack,
        )
    }

    /**
     * Writes the receipt text to `tmp/` and opens the share sheet.
     *
     * @return true when the sheet was presented; false when there is no view
     * controller or the file could not be written, so the form stays open.
     */
    @OptIn(ExperimentalForeignApi::class)
    private fun shareReceipt(text: String): Boolean {
        val name = "struk-${NSUUID().UUIDString.take(8)}.txt"
        val file = Path(NSTemporaryDirectory(), name)
        val written = runCatching {
            SystemFileSystem.sink(file).buffered().use { sink ->
                sink.write(text.encodeToByteArray())
            }
        }.isSuccess
        if (!written) return false
        val path = file.toString()
        val controller = topViewController() ?: return false
        val sheet = UIActivityViewController(
            activityItems = listOf(NSURL.fileURLWithPath(path)),
            applicationActivities = null,
        )
        // The Kotlin/Native UIKit bindings expose neither
        // `popoverPresentationController` nor `valueForKey`, and an iPhone
        // (the only target verified so far) presents this sheet modally. The
        // iPad anchor stays on the Tahap 5 list until a device can test it.
        controller.presentViewController(sheet, animated = true, completion = null)
        return true
    }

    /** Simple blocking alert; used for "not available here" messages. */
    private fun alert(message: String) {
        val controller = topViewController() ?: return
        val alert = UIAlertController.alertControllerWithTitle(
            title = "Invois",
            message = message,
            preferredStyle = UIAlertControllerStyleAlert,
        )
        alert.addAction(
            platform.UIKit.UIAlertAction.actionWithTitle(
                title = "Mengerti",
                style = platform.UIKit.UIAlertActionStyleDefault,
                handler = null,
            ),
        )
        controller.presentViewController(alert, animated = true, completion = null)
    }
}

/**
 * Top-most view controller, so a sheet or alert is not presented from a
 * controller that is already covered.
 */
internal fun topViewController(): UIViewController? {
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (top?.presentedViewController != null) {
        top = top.presentedViewController
    }
    return top
}
