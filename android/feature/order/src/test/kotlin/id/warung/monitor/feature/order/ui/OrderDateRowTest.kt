package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "Tgl pesanan" row sits under the customer name and opens the day picker;
 * the day it returns must reach the repository as the order's instant.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrderDateRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingRepository : OrderRepository {
        var last: CreateOrderUiState? = null
        override fun observeAll(): Flow<List<OrderWithItems>> = flowOf(emptyList())
        override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? = null
        override suspend fun save(state: CreateOrderUiState, id: Long?): Long {
            last = state
            return 1L
        }
        override suspend fun delete(id: Long): Boolean = true
        override fun observeStoreSettings(): Flow<StoreSettings> = flowOf(StoreSettings())
        override suspend fun storeSettings(): StoreSettings = StoreSettings()
        override suspend fun saveStoreSettings(settings: StoreSettings) = Unit
        override suspend fun deleteStoreSettings(): Boolean = true
    }

    private val product = CatalogProduct(
        id = "cat_1",
        name = "Pempek bulat",
        price = 10_000,
        badgeColor1 = androidx.compose.ui.graphics.Color(0xFF25D366),
        badgeColor2 = androidx.compose.ui.graphics.Color(0xFF0B6B33),
        badgeLabel = "PB",
    )

    private val initialState = CreateOrderUiState(
        catalog = listOf(product),
        selectedItems = listOf(OrderItem(product, 1)),
        customer = id.warung.monitor.feature.order.domain.CustomerInfo(
            name = "Ahmad",
            dateText = "15 Des 2026 14:30",
        ),
    )

    @Test
    fun the_date_row_lives_in_the_customer_card_and_opens_the_picker() {
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                initialState = initialState,
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
            )
        }

        composeRule.onNodeWithTag("order-date-row").assertExists()
        composeRule.onNodeWithText("15 Des 2026 14:30").assertExists()

        composeRule.onNodeWithTag("order-date-row").performClick()
        composeRule.onNodeWithTag("order-date-picker").assertExists()
    }

    @Test
    fun a_picked_day_reaches_the_repository_as_the_order_instant() {
        val repository = RecordingRepository()
        // A day far in the past: the picker refuses future days, so the
        // initial selection must always be selectable whatever "today" is.
        // The instant is set explicitly so the assertion does not depend on
        // the wall clock the test host happens to run at.
        val original = java.time.LocalDateTime.of(2020, 12, 15, 14, 30)
            .atZone(java.time.ZoneId.of("Asia/Makassar"))
            .toInstant()
            .toEpochMilli()
        val past = initialState.copy(
            customer = initialState.customer.copy(
                dateText = "15 Des 2020 14:30",
                orderInstant = original,
            ),
        )
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialState = past,
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
            )
        }

        composeRule.onNodeWithTag("order-date-row").performClick()
        composeRule.onNodeWithTag("order-date-confirm").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("order-save-bar").performClick()
        composeRule.waitForIdle()

        val sent = repository.last
        assertNotNull(sent)
        assertEquals("15 Des 2020 14:30", sent?.customer?.dateText)
        // The picked day keeps the clock time that was already on screen.
        assertEquals(
            java.time.LocalDateTime.of(2020, 12, 15, 14, 30)
                .atZone(java.time.ZoneId.of("Asia/Makassar"))
                .toInstant()
                .toEpochMilli(),
            sent?.customer?.orderInstant,
        )
    }
}
