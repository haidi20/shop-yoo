package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.Color
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.PaymentMethod
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every durable local write must wake the debounced Google Drive sync. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncLocalChangeTriggerTest {

    private lateinit var database: MonitorDatabase
    private var changes = 0

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun trigger() {
        changes += 1
    }

    private fun orderRepository(): RoomOrderRepository = RoomOrderRepository(
        dao = database.orders(),
        storeDao = database.storeSettings(),
        onLocalChange = { trigger() },
        now = { 1_000L },
        deviceId = { "android-test" },
    )

    private fun catalogRepository(): RoomCatalogRepository = RoomCatalogRepository(
        dao = database.catalog(),
        seedDefaults = false,
        onLocalChange = { trigger() },
        now = { 1_000L },
        deviceId = { "android-test" },
    )

    private fun paymentMethodRepository(): RoomPaymentMethodRepository = RoomPaymentMethodRepository(
        dao = database.paymentMethods(),
        onLocalChange = { trigger() },
        now = { 1_000L },
        deviceId = { "android-test" },
    )

    @Test
    fun orderSaveAndDeleteTriggerSync() = runTest {
        val repository = orderRepository()
        val state = CreateOrderUiState(
            customer = CustomerInfo(name = "Ahmad", phone = "628111"),
            selectedItems = listOf(OrderItem(defaultPempekCatalog().first(), 2)),
            paymentMethod = "QRIS",
        )

        val id = repository.save(state)
        assertEquals(1, changes)

        assertTrue(repository.delete(id))
        assertEquals(2, changes)
    }

    @Test
    fun storeSettingsSaveAndDeleteTriggerSync() = runTest {
        val repository = orderRepository()

        repository.saveStoreSettings(StoreSettings(name = "Warung"))
        assertEquals(1, changes)

        assertTrue(repository.deleteStoreSettings())
        assertEquals(2, changes)
    }

    @Test
    fun catalogUpsertDeleteAndReportToggleTriggerSync() = runTest {
        val repository = catalogRepository()
        val product = CatalogProduct(
            id = "p-1",
            name = "Pempek",
            subtitle = null,
            price = 10_000,
            badgeColor1 = Color(0xFF000000),
            badgeColor2 = Color(0xFF000000),
            badgeLabel = "",
            showInReport = true,
        )

        repository.upsert(product)
        assertEquals(1, changes)

        assertTrue(repository.setShowInReport("p-1", false))
        assertEquals(2, changes)

        assertTrue(repository.delete("p-1"))
        assertEquals(3, changes)
    }

    @Test
    fun paymentMethodUpsertAndDeleteTriggerSync() = runTest {
        val repository = paymentMethodRepository()

        repository.upsert(PaymentMethod(id = "cash", name = "Tunai"))
        assertEquals(1, changes)

        assertTrue(repository.delete("cash"))
        assertEquals(2, changes)
    }
}
