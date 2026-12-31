package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * The object graph the iOS shell and Android's Hilt module now share.
 *
 * Android covered the wiring through its Robolectric tests before; this runs
 * the same container against a real Room file on the simulator, so a wrong DAO
 * or a missing tombstone recorder fails on the side that used to have no test
 * at all.
 */
class OrdersContainerIosTest {

    @Test
    fun the_container_wires_repositories_that_round_trip_one_order() = runBlocking<Unit> {
        val path = testDatabasePath()
        val database = MonitorDatabase.open(path)
        val engine = IosReportEngine()
        val container = OrdersContainer(
            database = database,
            deviceId = { "ios-container" },
            reportEngine = engine,
            purchaseEngine = engine,
            transferEngine = IosTransferEngine(),
            seedCatalogDefaults = false,
            ownsDatabase = false,
        )
        try {
            assertEquals(emptyList(), container.catalogRepository.all())

            val orderId = container.orderRepository.save(
                CreateOrderUiState().copy(
                    customer = CreateOrderUiState().customer.copy(name = "Sari"),
                    selectedItems = emptyList(),
                    customChargeAmount = "12500",
                    customChargeDesc = "Jasa bungkus",
                    mode = id.warung.monitor.feature.order.domain.OrderScreenMode.ChargeWithoutCatalog,
                ),
            )

            val saved = container.orderRepository.load(orderId)
            assertEquals("Sari", saved?.second?.customer?.name)
            assertEquals(12_500, saved?.second?.grandTotal)

            val report = container.reportRepository.summarizeFromDbBounds(
                path,
                // A bounded window: the engine rejects anything wider than
                // a leap year, and Long.MAX_VALUE would overflow the SQL.
                id.warung.monitor.feature.order.domain.PeriodBounds(
                    startMillis = 1_797_350_400_000L,
                    endMillis = 1_800_000_000_000L,
                    zoneId = "Asia/Makassar",
                ),
                emptySet(),
            )
            assertNotNull(report, "the report repository must reach the engine")
            assertEquals(1, report.transactions.orderCount, report.toString())

            // The LAN screen gets a transfer repository backed by a real
            // engine, not the null-engine fallback that only shows
            // "mesin laporan tidak tersedia".
            assertNotNull(
                container.transferRepository.newCancelHandle(),
                "the container must hand the LAN screen a transfer engine",
            )
        } finally {
            container.close()
            runCatching { database.close() }
            removeDatabase(path)
        }
    }

    @Test
    fun a_container_that_owns_the_database_closes_it() = runBlocking {
        val path = testDatabasePath()
        val owned = OrdersContainer(
            database = MonitorDatabase.open(path),
            deviceId = { "ios-owned" },
            reportEngine = IosReportEngine(),
            purchaseEngine = IosReportEngine(),
            transferEngine = IosTransferEngine(),
            ownsDatabase = true,
        )
        val database = owned.database
        owned.close()

        val reopened = MonitorDatabase.open(path)
        try {
            assertEquals(0, reopened.orders().all().size)
        } finally {
            reopened.close()
            database.close()
            removeDatabase(path)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-container-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }
}
