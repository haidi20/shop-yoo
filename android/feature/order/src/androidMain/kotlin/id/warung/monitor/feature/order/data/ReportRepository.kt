package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs report reads off the main thread.
 *
 * Periods, grouping, and totals are computed by [ReportEngine] (Rust) from the
 * database file; Kotlin never maps an order list for a report. A `null` engine
 * means the native library is missing, and callers show the reason instead of
 * a report.
 */
class ReportRepository(
    private val engine: ReportEngine?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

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
