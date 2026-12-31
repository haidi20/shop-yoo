package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import id.warung.monitor.core.database.OrderWithItems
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
    fun decodeLogo(bytes: ByteArray): ImageBitmap?

    /** Renders and shares the receipt of one saved order. */
    fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings)

    companion object {
        /** Used by previews and tests: draws no logo and shares nothing. */
        val Noop: OrderPlatformUi = object : OrderPlatformUi {
            override fun decodeLogo(bytes: ByteArray): ImageBitmap? = null

            override fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings) = Unit
        }
    }
}

/** Host-provided platform services; defaults to [OrderPlatformUi.Noop]. */
val LocalOrderPlatformUi = staticCompositionLocalOf<OrderPlatformUi> { OrderPlatformUi.Noop }
