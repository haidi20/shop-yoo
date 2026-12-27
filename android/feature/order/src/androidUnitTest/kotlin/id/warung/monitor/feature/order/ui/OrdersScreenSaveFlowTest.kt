package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderTotals
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * After saving, the form returns to the dashboard; "Simpan + Bagikan" only
 * returns once the share sheet really opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrdersScreenSaveFlowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingRepository : OrderRepository {
        var saves = 0
        override fun observeRevision(): Flow<OrderRevision> = flowOf(OrderRevision(0, 0))
        override fun observeTotals(): Flow<OrderTotals> = flowOf(OrderTotals())
        override fun observeChart(
            start: Long,
            end: Long,
        ): Flow<List<OrderChartPoint>> = flowOf(emptyList())
        override suspend fun countOrders(start: Long, end: Long): Int = 0
        override suspend fun pageOrders(
            start: Long,
            end: Long,
            cursor: OrderCursor?,
            limit: Int,
        ): List<OrderWithItems> = emptyList()
        override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? = null
        override suspend fun save(state: CreateOrderUiState, id: Long?): Long {
            saves += 1
            return id ?: 1L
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
    )

    @Test
    fun saving_returns_to_the_dashboard() {
        val repository = RecordingRepository()
        var back = 0
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialState = initialState,
                onBack = { back += 1 },
            )
        }

        composeRule.onNodeWithTag("order-save-bar").performClick()
        composeRule.waitForIdle()

        assertEquals(1, repository.saves)
        assertEquals(1, back)
    }

    @Test
    fun a_successful_share_returns_to_the_dashboard() {
        val repository = RecordingRepository()
        var back = 0
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialState = initialState,
                onBack = { back += 1 },
                onShareReceipt = { true },
            )
        }

        composeRule.onNodeWithTag("order-send").performClick()
        composeRule.waitForIdle()

        assertEquals(1, repository.saves)
        assertEquals(1, back)
    }

    @Test
    fun a_failed_share_stays_on_the_form() {
        val repository = RecordingRepository()
        var back = 0
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialState = initialState,
                onBack = { back += 1 },
                onShareReceipt = { false },
            )
        }

        composeRule.onNodeWithTag("order-send").performClick()
        composeRule.waitForIdle()

        // The order is saved, but the cashier stays so they can retry sharing.
        assertEquals(1, repository.saves)
        assertEquals(0, back)
    }
}
