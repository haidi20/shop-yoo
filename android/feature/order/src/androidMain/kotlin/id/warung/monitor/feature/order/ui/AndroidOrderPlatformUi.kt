package id.warung.monitor.feature.order.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.LogoImage
import id.warung.monitor.feature.order.data.OrderShareHelper
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings

/**
 * Android implementation of the shared order UI platform seam.
 *
 * [decodeLogo] reuses [LogoImage], which samples the stored PNG instead of
 * decoding it at full size; [shareSavedOrder] reuses [OrderShareHelper] so the
 * share-sheet behaviour stays identical to the pre-migration screen; and
 * [rememberLogoPicker] reuses the Activity Result launchers behind the gallery
 * and camera buttons.
 */
class AndroidOrderPlatformUi(private val context: Context) : OrderPlatformUi {

    override fun decodeLogo(bytes: ByteArray): ImageBitmap? =
        LogoImage.decode(bytes)?.asImageBitmap()

    override fun shareSavedOrder(saved: OrderWithItems, store: StoreSettings) {
        OrderShareHelper.shareSavedOrder(context, saved, store)
    }

    @Composable
    override fun rememberLogoPicker(onPicked: (ByteArray) -> Unit): LogoPickerActions =
        rememberLogoPickerActions(onPicked)

    override fun shareOrder(state: CreateOrderUiState, store: StoreSettings): Boolean =
        OrderShareHelper.shareOrder(context, state, store)

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        androidx.activity.compose.BackHandler(enabled = enabled, onBack = onBack)
    }

    @Composable
    override fun LanTransferRoute(args: LanTransferRouteArgs) {
        id.warung.monitor.feature.order.ui.LanTransferRoute(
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

    override fun showMessage(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    @Composable
    override fun rememberContactPicker(
        onPicked: (name: String, phone: String) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit = rememberContactPickerAction(onPicked, onError)
}
