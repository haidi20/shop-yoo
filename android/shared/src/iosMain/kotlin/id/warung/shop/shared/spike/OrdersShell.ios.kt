package id.warung.shop.shared.spike

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.monitorDatabasePath
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.data.IosDeviceId
import id.warung.monitor.feature.order.data.IosReportEngine
import id.warung.monitor.feature.order.data.IosTransferEngine
import id.warung.monitor.feature.order.data.OrdersContainer
import id.warung.monitor.feature.order.ui.IosOrderPlatformUi
import id.warung.monitor.feature.order.ui.IosOrderTransferFiles
import id.warung.monitor.feature.order.ui.LocalOrderPlatformUi
import id.warung.monitor.feature.order.ui.LocalOrderTransferFiles
import id.warung.monitor.feature.order.ui.OrderRoute
import id.warung.monitor.feature.order.ui.OrderRouteHost
import platform.Foundation.NSBundle

/**
 * Manual composition root of the iOS order app.
 *
 * Hilt is Android-only, so this is the iOS `AppContainer`: it opens the Room
 * database once, builds the same repositories `AppModule` provides on
 * Android, and hands them to the shared [OrderRouteHost]. The database is
 * closed when the shell leaves composition so an idle app does not hold the
 * file open.
 *
 * The report and purchase screens read through [IosReportEngine], the same
 * `report-engine` Android reaches through UniFFI, so both platforms compute
 * the same numbers from the same file. Exporting through a file descriptor is
 * Android-only; the iOS seam points the cashier at the LAN menu instead.
 */
@Composable
fun IosOrdersShell(darkTheme: Boolean) {
    val dbPath = remember { monitorDatabasePath() }
    val database = remember(dbPath) { MonitorDatabase.open(dbPath) }
    LaunchedEffect(database) {
        println("SHOPYOO_ORDERS_DB $dbPath")
    }
    val deviceId = remember { IosDeviceId() }
    // The same object graph Android builds in Hilt; only the engines differ,
    // because iOS calls the C ABI instead of UniFFI.
    val container = remember(database) {
        // One engine object serves both report and purchase calls: the C ABI
        // keeps no state between calls, only the schema handles it returns.
        val engine = IosReportEngine()
        OrdersContainer(
            database = database,
            deviceId = deviceId::current,
            reportEngine = engine,
            purchaseEngine = engine,
            transferEngine = IosTransferEngine(),
            // Production behaviour: an iPhone starts with an empty catalog
            // until the cashier fills it.
            seedCatalogDefaults = false,
            ownsDatabase = true,
        )
    }
    val platform = remember { IosOrderPlatformUi() }
    val files = remember { IosOrderTransferFiles() }
    DisposableEffect(container) {
        onDispose { container.close() }
    }

    var dark by rememberSaveable { mutableStateOf(darkTheme) }
    OrderRoute(
        appVersion = appVersion(),
        darkTheme = dark,
        onToggleTheme = { dark = !dark },
    ) { version, isDark, toggleTheme ->
        CompositionLocalProvider(
            LocalOrderPlatformUi provides platform,
            LocalOrderTransferFiles provides files,
        ) {
            OrderRouteHost(
                files = files,
                repository = container.orderRepository,
                catalogRepository = container.catalogRepository,
                paymentMethodRepository = container.paymentMethodRepository,
                purchaseRepository = container.purchaseRepository,
                purchaseAnalyticsRepository = container.purchaseAnalyticsRepository,
                reportRepository = container.reportRepository,
                reportDbPath = dbPath,
                transferRepository = container.transferRepository,
                deviceId = deviceId::current,
                appVersion = version,
                darkTheme = isDark,
                onToggleTheme = toggleTheme,
                onOpenBackup = {
                    platform.showMessage(
                        "Cadangan Google Drive belum tersedia di iOS. " +
                            "Gunakan Kirim lewat Wi-Fi.",
                    )
                },
            )
        }
    }
}

/** Marketing version of the bundle; the meta line records it. */
private fun appVersion(): String =
    (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String)
        .orEmpty()
