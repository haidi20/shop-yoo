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
import id.warung.monitor.feature.order.ui.LanTransferRoute
import platform.Foundation.NSBundle

/**
 * Root of the iOS shell: the Phase 0 probe, plus the real "Pindahkan data"
 * screen once the cashier taps into it.
 *
 * Only the "Pindahkan data" screen is wired so far; the rest of the order UI
 * still has to move to `commonMain` (ios-migration-plan Tahap 3). Opening the
 * transfer screen here is enough to run a real send or receive on a device.
 */
@Composable
fun IosAppRoot(rustStatus: String) {
    var showTransfer by rememberSaveable { mutableStateOf(false) }
    if (showTransfer) {
        TransferShell(onBack = { showTransfer = false })
    } else {
        Phase0SpikeScreen(
            rustStatus = rustStatus,
            onOpenTransfer = { showTransfer = true },
        )
    }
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

    LanTransferRoute(
        repository = repository,
        dbPath = dbPath,
        deviceId = { deviceId.current() },
        storeName = settings?.name.orEmpty(),
        zoneId = settings?.timeZone ?: "Asia/Makassar",
        appVersion = appVersion(),
        onBack = onBack,
    )
}

/** Marketing version of the bundle; the meta line records it. */
private fun appVersion(): String =
    (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String)
        .orEmpty()
