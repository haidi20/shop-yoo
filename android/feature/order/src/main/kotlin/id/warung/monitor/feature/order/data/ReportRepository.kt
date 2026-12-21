package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportItemInput
import id.warung.monitor.feature.order.domain.ReportOrderInput
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Maps saved orders to engine records and runs the report off the main thread.
 *
 * Mapping is all this class does; periods, grouping and totals are computed by
 * [ReportEngine] (Rust). A `null` engine means the native library is missing,
 * and callers show the reason instead of a report.
 */
class ReportRepository(
    private val engine: ReportEngine?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    /**
     * Orders as engine records; item snapshots are kept as stored.
     *
     * [hiddenProductIds] are catalog products the cashier hid from the
     * Products tab; a line whose id is not in the catalog stays visible.
     */
    fun toInputs(
        orders: List<OrderWithItems>,
        hiddenProductIds: Set<String> = emptySet(),
    ): List<ReportOrderInput> = orders.map { saved ->
        ReportOrderInput(
            id = saved.order.id,
            createdAt = saved.order.createdAt,
            grandTotal = saved.order.grandTotal,
            customerName = saved.order.customerName,
            paymentMethod = saved.order.paymentMethod,
            items = saved.items.map { item ->
                ReportItemInput(
                    productId = item.productId,
                    name = item.name,
                    badgeLabel = item.badgeLabel,
                    unitPrice = item.price,
                    qty = item.qty,
                    visible = item.productId !in hiddenProductIds,
                )
            },
        )
    }

    suspend fun transactions(
        orders: List<OrderWithItems>,
        period: ReportPeriod,
    ): TransactionReport? = withContext(dispatcher) {
        engine?.summarizeTransactions(period, toInputs(orders))
    }

    suspend fun products(
        orders: List<OrderWithItems>,
        period: ReportPeriod,
        hiddenProductIds: Set<String> = emptySet(),
    ): ProductReport? = withContext(dispatcher) {
        engine?.summarizeProducts(period, toInputs(orders, hiddenProductIds))
    }

    /**
     * Both tabs read straight from the database by the engine.
     *
     * No order list is loaded in Kotlin: the engine opens [dbPath] read-only
     * and returns only the bounded result.
     */
    suspend fun summarizeFromDb(
        dbPath: String,
        period: ReportPeriod,
        hiddenProductIds: Set<String> = emptySet(),
    ): ReportResult? = withContext(dispatcher) {
        engine?.summarizeFromDb(dbPath, period, hiddenProductIds)
    }

    /**
     * Both tabs for a window the UI already decided.
     *
     * The window comes from [ReportEngine.periodBounds], so the SQL `WHERE`
     * is the app's decision, not a second derivation inside the engine.
     */
    suspend fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String> = emptySet(),
    ): ReportResult? = withContext(dispatcher) {
        engine?.summarizeFromDbBounds(dbPath, bounds, hiddenProductIds)
    }

    /**
     * A handle for the next [summarizeFromDbBoundsCancellable] call, or `null`
     * when the engine is missing. A new handle is made per read because a
     * cancelled token is never reset.
     */
    fun newCancelHandle(): ReportCancelHandle? = engine?.newCancelHandle()

    /**
     * Both tabs for a caller-decided window, stoppable between pages.
     *
     * The engine throws [id.warung.monitor.feature.order.domain.ReportFailure]
     * when [cancel] fires, so the caller sees a cancelled read, not an empty
     * period.
     */
    suspend fun summarizeFromDbBoundsCancellable(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String> = emptySet(),
        cancel: ReportCancelHandle,
    ): ReportResult? = withContext(dispatcher) {
        engine?.summarizeFromDbBoundsCancellable(dbPath, bounds, hiddenProductIds, cancel)
    }

    /**
     * Resolves a period to the window Kotlin will pass to the engine.
     *
     * Off the main thread like the report calls: it reaches Rust through
     * UniFFI.
     */
    suspend fun periodBounds(period: ReportPeriod): PeriodBounds? = withContext(dispatcher) {
        engine?.periodBounds(period)
    }
}
