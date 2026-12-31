package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.buildOrderText
import id.warung.monitor.feature.order.data.IosReceiptRenderer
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
 * The receipt is shared as a PNG drawn by [IosReceiptRenderer], which walks the
 * same layout helpers as the Android renderer. When Core Graphics cannot draw
 * (for example an unreadable logo), the plain text is shared instead of failing
 * silently, so the customer still receives the invoice. Contact and logo
 * pickers explain themselves through an alert.
 */
class IosOrderPlatformUi : OrderPlatformUi {

    override fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings) {
        shareReceipt(OrderMapper.toReceiptState(saved, store), store)
    }

    override fun shareOrder(
        state: id.warung.monitor.feature.order.domain.CreateOrderUiState,
        store: StoreSettings,
    ): Boolean = shareReceipt(state, store)

    override fun showMessage(message: String) {
        // Feedback, not a question: a toast does not block the form and does
        // not leave a success alert on screen for the next order.
        topViewController()?.let { controller -> showToast(message, controller) }
    }

    @Composable
    override fun rememberContactPicker(
        onPicked: (name: String, phone: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit = rememberIosContactPicker(onPicked, onError)

    @Composable
    override fun rememberLogoPicker(onPicked: (ByteArray) -> Unit): LogoPickerActions {
        val picker = rememberIosLogoPicker(onPicked = onPicked, onError = ::alert)
        return LogoPickerActions(
            pickGallery = picker::pickGallery,
            takePhoto = picker::takePhoto,
        )
    }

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
     * Renders the receipt to PNG in `tmp/` and opens the share sheet.
     *
     * A PNG is what the cashier expects in WhatsApp: the customer sees the
     * receipt layout instead of plain text. If the image cannot be drawn the
     * text is shared instead, so a rendering bug never blocks an order.
     *
     * @return true when the sheet was presented; false when there is no view
     * controller or the file could not be written, so the form stays open.
     */
    @OptIn(ExperimentalForeignApi::class)
    private fun shareReceipt(
        state: id.warung.monitor.feature.order.domain.CreateOrderUiState,
        store: StoreSettings,
    ): Boolean {
        val controller = topViewController() ?: return false
        val id = NSUUID().UUIDString.take(8)
        val png = Path(NSTemporaryDirectory(), "struk-$id.png")
        val rendered = runCatching { renderer.write(state, store, png.toString()) }
            .getOrDefault(false)
        val path = if (rendered) {
            png.toString()
        } else {
            deleteTemporaryFile(png.toString())
            // Fallback keeps the share button working when the logo is
            // corrupt or Core Graphics refuses; the invoice is still text.
            val textFile = Path(NSTemporaryDirectory(), "struk-$id.txt")
            val written = runCatching {
                SystemFileSystem.sink(textFile).buffered().use { sink ->
                    sink.write(buildOrderText(state, store).encodeToByteArray())
                }
            }.isSuccess
            if (!written) {
                deleteTemporaryFile(textFile.toString())
                return false
            }
            textFile.toString()
        }
        val sheet = UIActivityViewController(
            activityItems = listOf(NSURL.fileURLWithPath(path)),
            applicationActivities = null,
        )
        // The destination app copies the PNG before the sheet closes, so the
        // `tmp/` original can be removed for both completion and cancellation.
        sheet.completionWithItemsHandler = { _, _, _, _ -> deleteTemporaryFile(path) }
        // iPad presents this sheet as a popover and throws without an anchor;
        // `presentSheet` supplies one when the popover controller exists.
        controller.presentSheet(sheet)
        return true
    }

    private val renderer = IosReceiptRenderer()

    /**
     * Blocking alert for messages that cannot be missed, e.g. a picker that
     * is unavailable. Ink errors keep the same function so both paths speak
     * with one voice.
     */
    private fun alert(message: String, title: String = "Invois") {
        val controller = topViewController() ?: return
        val alert = UIAlertController.alertControllerWithTitle(
            title = title,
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
