package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import id.warung.monitor.feature.order.data.CatalogRepository
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.data.PaymentMethodRepository
import id.warung.monitor.feature.order.data.PurchaseAnalyticsRepository
import id.warung.monitor.feature.order.data.PurchaseRepository
import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.data.ReportTransferRepository

/**
 * Android entry point of the order feature.
 *
 * The whole flow now lives in the shared [OrderRouteHost]; this wrapper only
 * binds the two platform seams: the UI services (logo decoding, share sheet,
 * contact picker, back gesture, LAN route) and the document pickers backed by
 * the Storage Access Framework.
 */
@Composable
fun AndroidOrderRoute(
    repository: OrderRepository? = null,
    catalogRepository: CatalogRepository? = null,
    paymentMethodRepository: PaymentMethodRepository? = null,
    purchaseRepository: PurchaseRepository? = null,
    purchaseAnalyticsRepository: PurchaseAnalyticsRepository? = null,
    reportRepository: ReportRepository? = null,
    reportDbPath: String? = null,
    transferRepository: ReportTransferRepository? = null,
    deviceId: suspend () -> String = { "" },
    appVersion: String = "",
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val platform = remember(context) { AndroidOrderPlatformUi(context) }
    val files = remember(context) { AndroidOrderTransferFiles(context) }
    CompositionLocalProvider(
        LocalOrderPlatformUi provides platform,
        LocalOrderTransferFiles provides files,
    ) {
        OrderRouteHost(
            files = files,
            repository = repository,
            catalogRepository = catalogRepository,
            paymentMethodRepository = paymentMethodRepository,
            purchaseRepository = purchaseRepository,
            purchaseAnalyticsRepository = purchaseAnalyticsRepository,
            reportRepository = reportRepository,
            reportDbPath = reportDbPath,
            transferRepository = transferRepository,
            deviceId = deviceId,
            appVersion = appVersion,
            darkTheme = darkTheme,
            onToggleTheme = onToggleTheme,
            onOpenBackup = onOpenBackup,
            modifier = modifier,
        )
    }
}
