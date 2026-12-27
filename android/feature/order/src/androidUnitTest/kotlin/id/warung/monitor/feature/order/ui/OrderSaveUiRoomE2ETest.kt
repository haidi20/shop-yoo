package id.warung.monitor.feature.order.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.data.RoomOrderRepository
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.formatDayAndClock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI-to-Room E2E for a future-dated order after the date migration.
 *
 * Steps: render the real order form -> confirm the future date in the Material
 * picker -> save from the bottom bar -> read the row from a real Room database
 * -> reload it through the same repository. The assertions cover the persisted
 * instant, rebuilt label, touch time, and absence of duplicate rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrderSaveUiRoomE2ETest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: MonitorDatabase
    private lateinit var repository: RoomOrderRepository

    private val zone = TimeZoneSetting.Wita.zone
    private val now = LocalDateTime(2026, 12, 22, 10, 0)
        .toInstant(zone)
        .toEpochMilliseconds()
    private val future = LocalDateTime(2027, 1, 5, 9, 0)
        .toInstant(zone)
        .toEpochMilliseconds()
    private val futureLabel = formatDayAndClock(future, zone)

    private val product = CatalogProduct(
        id = "cat_1",
        name = "Pempek bulat",
        price = 10_000,
        badgeColor1 = Color(0xFF25D366),
        badgeColor2 = Color(0xFF0B6B33),
        badgeLabel = "PB",
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomOrderRepository(database.orders(), database.storeSettings()) { now }
        runBlocking {
            repository.saveStoreSettings(StoreSettings(timeZone = TimeZoneSetting.Wita))
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun saving_a_future_dated_order_from_the_form_reaches_room_and_reloads() {
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialState = CreateOrderUiState(
                    catalog = listOf(product),
                    selectedItems = listOf(OrderItem(product, 1)),
                    customer = CustomerInfo(
                        name = "Ahmad",
                        dateText = futureLabel,
                        orderInstant = future,
                    ),
                ),
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
                onShareReceipt = { true },
                now = { now },
            )
        }

        composeRule.onNodeWithTag("order-date-row").assertExists()
        composeRule.onNodeWithText(futureLabel).assertExists()
        composeRule.onNodeWithTag("order-date-row").performClick()
        composeRule.onNodeWithTag("order-date-picker").assertExists()
        composeRule.onNodeWithTag("order-date-confirm").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("order-send").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { database.orders().count() == 1 }
        }

        val saved = runBlocking { database.orders().all().single() }
        assertEquals(1, runBlocking { database.orders().count() })
        assertEquals(future, saved.order.createdAt)
        assertEquals(now, saved.order.updatedAt)
        assertEquals(futureLabel, saved.order.dateText)
        assertEquals("Ahmad", saved.order.customerName)

        val reloaded = runBlocking { repository.load(saved.order.id) }!!.second
        assertEquals(future, reloaded.customer.orderInstant)
        assertEquals(futureLabel, reloaded.customer.dateText)
    }
}
