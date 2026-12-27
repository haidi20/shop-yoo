package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderTotals
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.HistoryWindow
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OrderPagerTest {

    private fun saved(id: Long, createdAt: Long) = OrderWithItems(
        order = OrderEntity(
            id = id,
            customerName = "Pelanggan $id",
            customerPhone = "",
            dateText = "",
            mode = "CatalogOrder",
            paymentMethod = "QRIS",
            instructions = "",
            discountIdr = "",
            shippingIdr = "",
            taxPercent = "",
            customChargeAmount = "",
            customChargeDesc = "",
            grandTotal = id * 1_000L,
            createdAt = createdAt,
            updatedAt = createdAt,
        ),
        items = emptyList(),
    )

    private class FakeOrderRepository(
        orders: List<OrderWithItems> = emptyList(),
    ) : OrderRepository {
        var orders = orders
        var countCalls = 0
        var pageCalls = 0
        var failure: Exception? = null
        var slowStart: Long? = null
        val slowGate = CompletableDeferred<Unit>()

        override fun observeRevision(): Flow<OrderRevision> = flowOf(OrderRevision(0, 0))
        override fun observeTotals(): Flow<OrderTotals> = flowOf(OrderTotals())
        override fun observeChart(
            start: Long,
            end: Long,
        ): Flow<List<OrderChartPoint>> = flowOf(emptyList())

        override suspend fun countOrders(start: Long, end: Long): Int {
            failure?.let { throw it }
            countCalls += 1
            return orders.count { it.order.createdAt in start until end }
        }

        override suspend fun pageOrders(
            start: Long,
            end: Long,
            cursor: OrderCursor?,
            limit: Int,
        ): List<OrderWithItems> {
            failure?.let { throw it }
            pageCalls += 1
            if (start == slowStart) slowGate.await()
            return orders
                .filter { it.order.createdAt in start until end }
                .sortedWith(
                    compareByDescending<OrderWithItems> { it.order.createdAt }
                        .thenByDescending { it.order.id },
                )
                .filter { row ->
                    cursor == null ||
                        row.order.createdAt < cursor.createdAt ||
                        (row.order.createdAt == cursor.createdAt && row.order.id < cursor.id)
                }
                .take(limit)
        }

        override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? = null
        override suspend fun save(state: CreateOrderUiState, id: Long?): Long = 0L
        override suspend fun delete(id: Long): Boolean = false
        override fun observeStoreSettings(): Flow<StoreSettings> = flowOf(StoreSettings())
        override suspend fun storeSettings(): StoreSettings = StoreSettings()
        override suspend fun saveStoreSettings(settings: StoreSettings) = Unit
        override suspend fun deleteStoreSettings(): Boolean = false
    }

    @Test
    fun refresh_loads_first_page_then_load_more_appends_until_exhausted() = runTest {
        val repository = FakeOrderRepository(
            listOf(saved(1, 100), saved(2, 200), saved(3, 300), saved(4, 400), saved(5, 500)),
        )
        val pager = OrderPager(
            repository = repository,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            pageSize = 2,
        )

        pager.refresh(HistoryWindow(0, 1_000))
        advanceUntilIdle()

        val first = pager.state.value
        assertEquals(listOf(5L, 4L), first.orders.map { it.order.id })
        assertEquals(5, first.totalCount)
        assertTrue(first.hasMore)
        assertFalse(first.loading)

        pager.loadMore()
        advanceUntilIdle()
        val second = pager.state.value
        assertEquals(listOf(5L, 4L, 3L, 2L), second.orders.map { it.order.id })
        assertTrue(second.hasMore)

        pager.loadMore()
        advanceUntilIdle()
        val last = pager.state.value
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), last.orders.map { it.order.id })
        assertFalse(last.hasMore)

        val callsAfterEnd = repository.pageCalls
        pager.loadMore()
        advanceUntilIdle()
        assertEquals(callsAfterEnd, repository.pageCalls)
    }

    @Test
    fun refresh_replaces_a_stale_in_flight_window() = runTest {
        val repository = FakeOrderRepository(
            listOf(saved(1, 100), saved(2, 200), saved(3, 300), saved(4, 400)),
        )
        val pager = OrderPager(
            repository = repository,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            pageSize = 2,
        )
        repository.slowStart = 100L

        pager.refresh(HistoryWindow(100L, 200L))
        runCurrent()

        pager.refresh(HistoryWindow(300L, 500L))
        advanceUntilIdle()
        repository.slowGate.complete(Unit)
        advanceUntilIdle()

        val state = pager.state.value
        assertEquals(listOf(4L, 3L), state.orders.map { it.order.id })
        assertEquals(2, state.totalCount)
        assertFalse(state.loading)
        assertFalse(state.hasMore)
    }

    @Test
    fun no_window_clears_the_list_without_querying() = runTest {
        val repository = FakeOrderRepository(listOf(saved(1, 100)))
        val pager = OrderPager(
            repository = repository,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        )

        pager.refresh(null)
        advanceUntilIdle()

        assertEquals(OrderPageState(), pager.state.value)
        assertEquals(0, repository.countCalls)
        assertEquals(0, repository.pageCalls)
    }

    @Test
    fun refresh_failure_shows_message_and_a_later_refresh_recovers() = runTest {
        val repository = FakeOrderRepository(listOf(saved(1, 100)))
        repository.failure = IllegalStateException("disk")
        val pager = OrderPager(
            repository = repository,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        )

        pager.refresh(HistoryWindow(0, 1_000))
        advanceUntilIdle()
        assertEquals("Gagal memuat pesanan", pager.state.value.error)
        assertTrue(pager.state.value.orders.isEmpty())

        repository.failure = null
        pager.refresh(HistoryWindow(0, 1_000))
        advanceUntilIdle()
        val state = pager.state.value
        assertNull(state.error)
        assertEquals(listOf(1L), state.orders.map { it.order.id })
    }
}
