package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The header delete button must ask before removing a saved order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrdersScreenDeleteTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingRepository : OrderRepository {
        val deleted = mutableListOf<Long>()
        override fun observeAll(): Flow<List<OrderWithItems>> = flowOf(emptyList())
        override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? = null
        override suspend fun save(state: CreateOrderUiState, id: Long?): Long = id ?: 1L
        override suspend fun delete(id: Long): Boolean {
            deleted += id
            return true
        }
        override fun observeStoreSettings(): Flow<StoreSettings> = flowOf(StoreSettings())
        override suspend fun storeSettings(): StoreSettings = StoreSettings()
        override suspend fun saveStoreSettings(settings: StoreSettings) = Unit
        override suspend fun deleteStoreSettings(): Boolean = true
    }

    @Test
    fun header_delete_asks_for_confirmation_before_removing_the_order() {
        val repository = RecordingRepository()
        var deletedCallback = 0
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                initialOrderId = 7L,
                repository = repository,
                onDeleted = { deletedCallback += 1 },
            )
        }

        composeRule.onNodeWithTag("order-delete").performClick()

        composeRule.onNodeWithText("Hapus pesanan?").assertIsDisplayed()
        assertEquals(emptyList<Long>(), repository.deleted)
        assertEquals(0, deletedCallback)

        composeRule.onNodeWithTag("order-delete-confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(7L), repository.deleted)
        assertEquals(1, deletedCallback)
    }
}
