package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCatalogProduct
import id.warung.monitor.feature.order.domain.TransferEntry
import id.warung.monitor.feature.order.domain.TransferRow
import id.warung.monitor.feature.order.domain.TransferTableRevision
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

class OrderDataIosTest {

    @Test
    fun order_saved_with_a_future_date_survives_close_and_reopen() = runBlocking {
        val path = testDatabasePath()
        removeDatabase(path)
        try {
            val futureInstant = 1_893_456_000_000L
            val first = MonitorDatabase.open(path)
            val orderId = try {
                val catalog = RoomCatalogRepository(first.catalog(), seedDefaults = true)
                val paymentMethods = RoomPaymentMethodRepository(first.paymentMethods())
                val repository = RoomOrderRepository(
                    dao = first.orders(),
                    storeDao = first.storeSettings(),
                    catalogRepository = catalog,
                    now = { 1_797_640_200_000L },
                )
                val state = CreateOrderUiState(
                    customer = CustomerInfo(
                        name = "Ahmad",
                        phone = "628111",
                        dateText = "",
                        orderInstant = futureInstant,
                    ),
                    selectedItems = listOf(OrderItem(defaultPempekCatalog().first(), 2)),
                    paymentMethod = "QRIS",
                    shippingIdr = "10000",
                )
                assertNotNull(catalog.all().firstOrNull())
                assertNotNull(paymentMethods.observeAll().first())
                repository.save(state)
            } finally {
                first.close()
            }

            val reopened = MonitorDatabase.open(path)
            try {
                val repository = RoomOrderRepository(
                    dao = reopened.orders(),
                    storeDao = reopened.storeSettings(),
                )
                val loaded = repository.load(orderId)
                assertNotNull(loaded)
                assertEquals("Ahmad", loaded.second.customer.name)
                assertEquals(futureInstant, loaded.second.customer.orderInstant)
                assertEquals(
                    TimeZoneSetting.Wita.format(futureInstant),
                    loaded.second.customer.dateText,
                )
                assertEquals(2, loaded.second.selectedItems.single().qty)
            } finally {
                reopened.close()
            }
        } finally {
            removeDatabase(path)
        }
    }

    @Test
    fun transfer_writer_rolls_back_nested_and_failed_batches() = runBlocking {
        val path = testDatabasePath()
        removeDatabase(path)
        try {
            val database = MonitorDatabase.open(path)
            try {
                val writer = TransferWriter(database)
                val product = transferProduct("cat-rollback")
                val insertProduct = TransferBatch(
                    entries = listOf(TransferEntry.Insert(TransferRow.CatalogProduct(product))),
                    skipped = 0,
                    lastLine = 1,
                    finished = true,
                )

                assertFailsWith<IllegalStateException> {
                    writer.inTransaction {
                        assertEquals(1, writer.write(insertProduct))
                        error("force outer rollback")
                    }
                }
                assertNull(database.catalog().all().firstOrNull { it.id == product.id })

                val firstRevision = TransferBatch(
                    entries = listOf(
                        TransferEntry.Insert(
                            TransferRow.TableRevision(transferRevision(revision = 1L)),
                        ),
                    ),
                    skipped = 0,
                    lastLine = 1,
                    finished = true,
                )
                assertEquals(1, writer.write(firstRevision))

                val conflicting = TransferBatch(
                    entries = listOf(
                        TransferEntry.Insert(
                            TransferRow.CatalogProduct(
                                transferProduct("cat-after-failure"),
                            ),
                        ),
                        TransferEntry.Insert(
                            TransferRow.TableRevision(transferRevision(revision = 1L)),
                        ),
                    ),
                    skipped = 0,
                    lastLine = 2,
                    finished = true,
                )
                assertFailsWith<Exception> { writer.write(conflicting) }

                assertEquals(1, database.tableConfigRevisions().count("cam-test"))
                assertNull(
                    database.catalog().all().firstOrNull { it.id == "cat-after-failure" },
                )
            } finally {
                database.close()
            }
        } finally {
            removeDatabase(path)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-order-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }

    private fun transferProduct(id: String): TransferCatalogProduct =
        TransferCatalogProduct(
            id = id,
            name = "Produk import",
            subtitle = null,
            price = 12_000L,
            badgeLabel = "PI",
            badgeColor1 = 0xFF4CAF50L,
            badgeColor2 = 0xFF1B5E20L,
            position = 1L,
            showInReport = true,
        )

    private fun transferRevision(revision: Long): TransferTableRevision =
        TransferTableRevision(
            id = 1L,
            cameraId = "cam-test",
            revision = revision,
            configJson = "{\"version\":2}",
            frameWidth = 1280L,
            frameHeight = 720L,
            aspectRatio = "16:9",
            createdAt = 42L,
        )
}
