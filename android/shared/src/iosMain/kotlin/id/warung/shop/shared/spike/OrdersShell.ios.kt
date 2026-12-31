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
import id.warung.monitor.core.database.RoomSyncTombstoneRecorder
import id.warung.monitor.core.database.monitorDatabasePath
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.data.IosDeviceId
import id.warung.monitor.feature.order.data.IosTransferEngine
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.RoomCatalogRepository
import id.warung.monitor.feature.order.data.RoomOrderRepository
import id.warung.monitor.feature.order.data.RoomPaymentMethodRepository
import id.warung.monitor.feature.order.data.RoomPurchaseRepository
import id.warung.monitor.feature.order.data.TransferWriter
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
 * Two Android services have no iOS implementation yet and are passed as
 * `null` instead of a fake:
 * - `ReportRepository` (`summarizeFromDb`) and `PurchaseAnalyticsRepository`
 *   need the report/purchase engines; `report-ffi` currently exports only
 *   `report_db_summary` for Swift, so the report screen shows its
 *   "mesin laporan tidak tersedia" state on iOS.
 * - Exports through a file descriptor are Android-only; the iOS seam explains
 *   that the LAN menu is the supported way to move data off the phone.
 * Sending and receiving over Wi-Fi already work through [IosTransferEngine].
 */
@Composable
fun IosOrdersShell(darkTheme: Boolean) {
    val dbPath = remember { monitorDatabasePath() }
    val database = remember(dbPath) { MonitorDatabase.open(dbPath) }
    LaunchedEffect(database) {
        println("SHOPYOO_ORDERS_DB $dbPath")
    }
    val deviceId = remember { IosDeviceId() }
    val tombstones = remember(database) { RoomSyncTombstoneRecorder(database.sync()) }
    val catalogRepository = remember(database) {
        RoomCatalogRepository(
            dao = database.catalog(),
            // Production behaviour: the sample catalog is a dev seed, and
            // an iPhone starts empty until the cashier fills it.
            seedDefaults = false,
            syncTombstones = tombstones,
            deviceId = deviceId::current,
        )
    }
    val paymentMethodRepository = remember(database) {
        RoomPaymentMethodRepository(
            dao = database.paymentMethods(),
            syncTombstones = tombstones,
            deviceId = deviceId::current,
        )
    }
    val orderRepository = remember(database) {
        RoomOrderRepository(
            dao = database.orders(),
            storeDao = database.storeSettings(),
            catalogRepository = catalogRepository,
            syncTombstones = tombstones,
            deviceId = deviceId::current,
        )
    }
    val purchaseRepository = remember(database) {
        RoomPurchaseRepository(
            dao = database.purchases(),
            syncTombstones = tombstones,
            deviceId = deviceId::current,
        )
    }
    val transferRepository = remember(database) {
        ReportTransferRepository(
            engine = IosTransferEngine(),
            writer = TransferWriter(
                database = database,
                localDeviceId = deviceId::current,
            ),
        )
    }
    val platform = remember { IosOrderPlatformUi() }
    val files = remember { IosOrderTransferFiles() }
    DisposableEffect(database) {
        onDispose { database.close() }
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
                repository = orderRepository,
                catalogRepository = catalogRepository,
                paymentMethodRepository = paymentMethodRepository,
                purchaseRepository = purchaseRepository,
                purchaseAnalyticsRepository = null,
                reportRepository = null,
                reportDbPath = dbPath,
                transferRepository = transferRepository,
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
