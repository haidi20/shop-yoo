package id.warung.monitor.feature.order.ui

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.LogoImage
import id.warung.monitor.feature.order.data.OrderShareHelper
import id.warung.monitor.feature.order.domain.StoreSettings

/**
 * Android implementation of the shared order UI platform seam.
 *
 * [decodeLogo] reuses [LogoImage], which samples the stored PNG instead of
 * decoding it at full size; [shareSavedOrder] reuses [OrderShareHelper] so the
 * share-sheet behaviour stays identical to the pre-migration screen.
 */
class AndroidOrderPlatformUi(private val context: Context) : OrderPlatformUi {

    override fun decodeLogo(bytes: ByteArray): ImageBitmap? =
        LogoImage.decode(bytes)?.asImageBitmap()

    override fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings) {
        OrderShareHelper.shareSavedOrder(context, saved, store)
    }
}
