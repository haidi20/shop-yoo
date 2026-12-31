package id.warung.shop.shared.spike

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.StoreSettingsEntity
import id.warung.monitor.core.database.monitorDatabasePath
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.data.IosDeviceId
import id.warung.monitor.feature.order.data.IosTransferEngine
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.ui.LanTransferRoute
import kotlin.time.Clock
import platform.Foundation.NSBundle

/**
 * Root of the iOS shell: the Phase 0 probe plus the two real entry points.
 *
 * "Buka Invois" opens the shared order shell (the whole MVP flow, Tahap 3);
 * "Pindahkan data" opens the transfer screen on its own so a send or receive
 * can be tested without walking through Settings. The probe stays first
 * because it keeps the Rust/Room status visible on a fresh install.
 */
@Composable
fun IosAppRoot(rustStatus: String) {
    // QA/demo seam: `simctl launch ... -shopYooStartScreen Orders` lands on
    // a given screen without walking the probe, so an install check can prove
    // the order shell composes. Without the default it starts at the probe.
    var screen by rememberSaveable { mutableStateOf(startScreen()) }
    when (IosScreen.valueOf(screen)) {
        IosScreen.Probe -> Phase0SpikeScreen(
            rustStatus = rustStatus,
            onOpenTransfer = { screen = IosScreen.Transfer.name },
            onOpenOrders = { screen = IosScreen.Orders.name },
        )
        IosScreen.Transfer -> TransferShell(onBack = { screen = IosScreen.Probe.name })
        // The order shell has no exit: it is the real app, and the probe is
        // only a first-run status page.
        IosScreen.Orders -> IosOrdersShell(darkTheme = true)
    }
}

/** Screens the iOS shell can show; saved by name so a relaunch keeps the last one. */
private enum class IosScreen {
    Probe,
    Transfer,
    Orders,
}

/** Initial screen from `-shopYooStartScreen`, falling back to the probe. */
private fun startScreen(): String {
    val requested = platform.Foundation.NSUserDefaults.standardUserDefaults
        .stringForKey("shopYooStartScreen")
    return IosScreen.entries.firstOrNull { it.name == requested }?.name
        ?: IosScreen.Probe.name
}

/**
 * Opens the production database once and hands it to the shared screen.
 *
 * Room stays the only writer: the repository only *reads* through Rust and
 * writes the batches Rust approved. The database is closed when the screen
 * leaves, so the file is not held open while the app sits in the background.
 */
@Composable
private fun TransferShell(onBack: () -> Unit) {
    val dbPath = remember { monitorDatabasePath() }
    val database = remember(dbPath) { MonitorDatabase.open(dbPath) }
    val deviceId = remember { IosDeviceId() }
    val repository = remember(database) {
        ReportTransferRepository(
            engine = IosTransferEngine(),
            writer = TransferWriter(
                database = database,
                localDeviceId = { deviceId.current() },
            ),
        )
    }
    val settings by produceState<StoreSettingsEntity?>(null, database) {
        value = runCatching { database.storeSettings().settings() }.getOrNull()
    }
    DisposableEffect(database) {
        onDispose { database.close() }
    }

    // The standalone transfer screen has no period filter, so it sends the
    // whole database by default; "hanya periode ini" then means today in the
    // store's zone, exactly what the screen shows above the switch.
    val zoneId = settings?.timeZone ?: "Asia/Makassar"
    LanTransferRoute(
        repository = repository,
        dbPath = dbPath,
        exportRequest = {
            TransferExportRequest(
                dbPath = dbPath,
                period = ReportPeriod(
                    preset = ReportPreset.Today,
                    zoneId = zoneId,
                    nowMillis = Clock.System.now().toEpochMilliseconds(),
                ),
                appVersion = appVersion(),
                nowMillis = Clock.System.now().toEpochMilliseconds(),
            )
        },
        deviceId = { deviceId.current() },
        storeName = settings?.name.orEmpty(),
        appVersion = appVersion(),
        onBack = onBack,
    )
}

/** Marketing version of the bundle; the meta line records it. */
private fun appVersion(): String =
    (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String)
        .orEmpty()
