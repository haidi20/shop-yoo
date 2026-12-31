package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.StoreSettings

/**
 * Platform services the shared order UI cannot implement itself.
 *
 * The screens in `commonMain` only know these two seams:
 *
 * - [decodeLogo] turns the stored PNG bytes into something Compose can draw.
 *   Decoding goes through `BitmapFactory` on Android and Skia on iOS, so the
 *   screen itself never imports a platform image type.
 * - [shareSavedOrder] hands one saved order to the platform share sheet.
 *
 * Every member has a safe default so a preview, a test, or a platform that
 * has not wired the seam yet still renders the screen instead of crashing.
 */
@Immutable
data class OrderPlatformHooks(
    val decodeLogo: (ByteArray) -> ImageBitmap? = { null },
    val shareSavedOrder: (OrderWithItems, StoreSettings) -> Unit = { _, _ -> },
)
