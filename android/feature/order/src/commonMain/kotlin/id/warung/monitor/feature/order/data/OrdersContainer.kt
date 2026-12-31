package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.RoomSyncTombstoneRecorder
import id.warung.monitor.core.database.SyncTombstoneRecorder
import id.warung.monitor.feature.order.domain.PurchaseEngine
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.TransferEngine

/**
 * The order/report object graph, built once per process.
 *
 * Android reaches this through Hilt and iOS builds it in `IosOrdersShell`;
 * keeping the wiring here means both platforms open the same DAOs, wrap the
 * same tombstones and export through the same [TransferWriter]. Only the three
 * engines differ, because Android calls UniFFI and iOS calls the C ABI.
 *
 * [ownsDatabase] exists for the iOS shell, which opens the file itself and
 * must close it when composition ends. Android's database lives for the whole
 * process, so its container never closes it.
 */
class OrdersContainer(
    val database: MonitorDatabase,
    deviceId: suspend () -> String,
    reportEngine: ReportEngine,
    purchaseEngine: PurchaseEngine,
    transferEngine: TransferEngine,
    seedCatalogDefaults: Boolean = false,
    private val ownsDatabase: Boolean = false,
    onLocalChange: suspend () -> Unit = {},
) {
    val syncTombstones: SyncTombstoneRecorder = RoomSyncTombstoneRecorder(database.sync())

    val catalogRepository: CatalogRepository = RoomCatalogRepository(
        dao = database.catalog(),
        seedDefaults = seedCatalogDefaults,
        syncTombstones = syncTombstones,
        deviceId = deviceId,
        onLocalChange = onLocalChange,
    )

    val paymentMethodRepository: PaymentMethodRepository = RoomPaymentMethodRepository(
        dao = database.paymentMethods(),
        syncTombstones = syncTombstones,
        deviceId = deviceId,
        onLocalChange = onLocalChange,
    )

    val orderRepository: OrderRepository = RoomOrderRepository(
        dao = database.orders(),
        storeDao = database.storeSettings(),
        catalogRepository = catalogRepository,
        syncTombstones = syncTombstones,
        deviceId = deviceId,
        onLocalChange = onLocalChange,
    )

    val purchaseRepository: PurchaseRepository = RoomPurchaseRepository(
        dao = database.purchases(),
        syncTombstones = syncTombstones,
        deviceId = deviceId,
        onLocalChange = onLocalChange,
    )

    val transferWriter: TransferWriter = TransferWriter(
        database = database,
        localDeviceId = deviceId,
    )

    val transferRepository: ReportTransferRepository =
        ReportTransferRepository(engine = transferEngine, writer = transferWriter)

    val reportRepository: ReportRepository = ReportRepository(reportEngine)

    val purchaseAnalyticsRepository: PurchaseAnalyticsRepository =
        PurchaseAnalyticsRepository(purchaseEngine)

    /** Closes the database only when this container opened it. */
    fun close() {
        if (ownsDatabase) database.close()
    }
}
