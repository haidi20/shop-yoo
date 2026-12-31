package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings

/**
 * Platform services the shared order UI cannot implement itself.
 *
 * The screens live in `commonMain`, so they cannot reach Android's
 * `BitmapFactory` or the share sheet directly. A platform module supplies one
 * [OrderPlatformUi] through [LocalOrderPlatformUi]:
 *
 * - [decodeLogo] turns the stored PNG bytes into an image Compose can draw.
 * - [shareSavedOrder] sends one saved order to the platform share sheet.
 *
 * The default implementation is a no-op so previews and tests render without
 * a platform host. On a real device the host always provides the real one.
 */
interface OrderPlatformUi {

    /** Decodes the stored logo; null when the bytes are empty or unreadable. */
    fun decodeLogo(bytes: ByteArray): ImageBitmap? =
        // Compose Multiplatform decodes PNG/JPEG on every target; the stored
        // logo was already downscaled to 480 px by the picker, so decoding it
        // at full size costs nothing worth a per-platform override.
        runCatching { bytes.decodeToImageBitmap() }.getOrNull()

    /** Renders and shares the receipt of one saved order. */
    fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings)

    /**
     * Shows a short confirmation line, e.g. "Pesanan disimpan".
     *
     * Android uses a Toast; a platform without one silently drops it, which
     * is why the shared screens never rely on it for anything but feedback.
     */
    fun showMessage(message: String) = Unit

    /**
     * Renders and shares the receipt of the order being created.
     *
     * @return true when the share sheet opened, false when the receipt could
     * not be rendered; the form only leaves after a successful share.
     */
    fun shareOrder(state: CreateOrderUiState, store: StoreSettings): Boolean = false

    /**
     * Picks a contact to fill the customer name and phone.
     *
     * [onPicked] receives the name and phone; [onError] receives a message the
     * screen shows as-is when the contact cannot be read or the permission is
     * denied. The default reports the "not available" message so a preview or
     * a platform without a contact picker still explains itself.
     */
    @Composable
    fun rememberContactPicker(
        onPicked: (name: String, phone: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit = {
        onError("Pemilih kontak tidak tersedia di perangkat ini. Isi nama dan no HP manual.")
    }

    /**
     * Handles the platform back gesture while enabled.
     *
     * Android routes the system back button here; iOS has no hardware back,
     * so the default no-op keeps the screen usable and the in-screen back
     * arrow remains the only exit.
     */
    @Composable
    fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = Unit

    /**
     * Launchers for the logo gallery and camera buttons.
     *
     * A composable member because the platform has to remember an activity
     * result launcher inside composition. The default does nothing, so a
     * preview or a platform without a picker still renders the page.
     */
    @Composable
    fun rememberLogoPicker(onPicked: (ByteArray) -> Unit): LogoPickerActions =
        LogoPickerActions(pickGallery = {}, takePhoto = {})
}

/** Buttons that open the gallery or the camera for a new store logo. */
class LogoPickerActions(
    val pickGallery: () -> Unit,
    val takePhoto: () -> Unit,
)

/** Used by previews, tests, and platforms without a share sheet yet. */
object NoopOrderPlatformUi : OrderPlatformUi {
    override fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings) = Unit
}

/** Host-provided platform services; defaults to [OrderPlatformUi.Noop]. */
val LocalOrderPlatformUi = staticCompositionLocalOf<OrderPlatformUi> { NoopOrderPlatformUi }
