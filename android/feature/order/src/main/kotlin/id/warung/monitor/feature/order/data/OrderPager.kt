package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.HistoryWindow
import id.warung.monitor.feature.order.domain.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** State of one filtered, keyset-paged history list. */
data class OrderPageState(
    val orders: List<OrderWithItems> = emptyList(),
    val totalCount: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
)

/**
 * Manual keyset pager for Home and History.
 *
 * The first page replaces the list; [loadMore] appends the next page using
 * the last order's `(created_at, id)` as the cursor. A newer [refresh] bumps
 * the generation so a slow query from an old filter can never overwrite it.
 */
class OrderPager(
    private val repository: OrderRepository,
    private val scope: CoroutineScope,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
) {
    private val _state = MutableStateFlow(OrderPageState())
    val state: StateFlow<OrderPageState> = _state.asStateFlow()

    private var window: HistoryWindow? = null
    private var refreshJob: Job? = null
    private var loadMoreJob: Job? = null
    private var generation = 0

    fun refresh(window: HistoryWindow?) {
        generation += 1
        val token = generation
        refreshJob?.cancel()
        loadMoreJob?.cancel()
        val previousWindow = this.window
        this.window = window
        if (window == null) {
            _state.value = OrderPageState()
            return
        }
        _state.value = if (previousWindow == window) {
            _state.value.copy(loading = true, loadingMore = false, error = null)
        } else {
            OrderPageState(loading = true)
        }
        refreshJob = scope.launch {
            try {
                val total = repository.countOrders(window.start, window.end)
                val page = repository.pageOrders(
                    start = window.start,
                    end = window.end,
                    cursor = null,
                    limit = pageSize,
                )
                if (token != generation) return@launch
                _state.value = OrderPageState(
                    orders = page,
                    totalCount = total,
                    hasMore = page.size < total,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token != generation) return@launch
                _state.value = OrderPageState(
                    error = error.toUserMessage("Gagal memuat pesanan"),
                )
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        val currentWindow = window ?: return
        val last = current.orders.lastOrNull() ?: return
        if (current.loading || current.loadingMore || !current.hasMore) return
        val token = generation
        _state.value = current.copy(loadingMore = true, error = null)
        loadMoreJob = scope.launch {
            try {
                val page = repository.pageOrders(
                    start = currentWindow.start,
                    end = currentWindow.end,
                    cursor = OrderCursor(last.order.createdAt, last.order.id),
                    limit = pageSize,
                )
                if (token != generation) return@launch
                val knownIds = _state.value.orders.mapTo(mutableSetOf()) { it.order.id }
                val appended = _state.value.orders + page.filterNot { it.order.id in knownIds }
                _state.value = _state.value.copy(
                    orders = appended,
                    loadingMore = false,
                    hasMore = page.size == pageSize && appended.size < _state.value.totalCount,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token != generation) return@launch
                _state.value = _state.value.copy(
                    loadingMore = false,
                    error = error.toUserMessage("Gagal memuat pesanan"),
                )
            }
        }
    }

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 50
    }
}
