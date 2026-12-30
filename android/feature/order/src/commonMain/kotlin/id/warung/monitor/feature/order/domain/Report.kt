package id.warung.monitor.feature.order.domain

/**
 * Report types and the engine contract.
 *
 * The maths lives in Rust (`report-engine`, exposed through `core-ffi`); this
 * module only describes the data in Kotlin terms so the UI and its tests never
 * depend on the generated UniFFI binding. The app module provides the FFI
 * implementation of [ReportEngine].
 */
enum class ReportPreset { Today, Week, Month, Range, All }

/**
 * Longest `Range` the picker accepts, in days, inclusive.
 *
 * Matches `report-engine`'s `MAX_RANGE_DAYS`: a leap year. A longer window
 * turns a report into a full export, so the picker refuses it before Rust
 * has to.
 */
const val REPORT_MAX_RANGE_DAYS: Long = 366

/** One period request, judged in the store's zone. */
data class ReportPeriod(
    val preset: ReportPreset,
    val startEpochDay: Long? = null,
    val endEpochDay: Long? = null,
    val zoneId: String,
    val nowMillis: Long,
)

/**
 * Half-open UTC window of a period.
 *
 * Kotlin resolves it once through [ReportEngine.periodBounds] and hands it to
 * [ReportEngine.summarizeFromDbBounds]; the engine uses the two millis as the
 * SQL `WHERE` verbatim. [zoneId] only labels the daily breakdown.
 */
data class PeriodBounds(
    val startMillis: Long,
    val endMillis: Long,
    val zoneId: String = "",
)

/** One day of the daily breakdown. */
data class DailyTotal(
    val date: String,
    val orderCount: Int,
    val revenue: Long,
)

/** One saved order inside the period, for the Transactions list. */
data class TransactionRow(
    val id: Long,
    val createdAt: Long,
    val date: String,
    val customerName: String,
    val paymentMethod: String,
    val grandTotal: Long,
    val itemCount: Int,
)

/** Totals of the Transactions tab. */
data class TransactionReport(
    val orderCount: Int,
    val revenue: Long,
    val average: Long,
    val daily: List<DailyTotal>,
    val rows: List<TransactionRow>,
    /** Whether [rows] was capped and more orders exist in the period. */
    val rowsTruncated: Boolean = false,
)

/** One product row of the Products tab. */
data class ProductSales(
    val key: String,
    val name: String,
    val badgeLabel: String,
    val qty: Long,
    val revenue: Long,
)

/** Totals of the Products tab. */
data class ProductReport(
    val totalQty: Long,
    val revenue: Long,
    val uniqueProducts: Int,
    val rows: List<ProductSales>,
    /** Whether some products were folded away by the display limit. */
    val productsTruncated: Boolean = false,
)

/** Both tabs for one period, read from the database by the engine. */
data class ReportResult(
    val transactions: TransactionReport,
    val products: ProductReport,
    val scannedOrders: Long,
)

/**
 * Report failure whose [message] is already safe to show in the UI.
 *
 * The FFI wrapper translates native errors into this type so screens never
 * depend on the generated binding.
 */
class ReportFailure(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * A read stopped because its [ReportCancelHandle] was cancelled.
 *
 * Kept apart from [ReportFailure]: the cashier asked for a newer period, so
 * the screen must drop this answer instead of showing "laporan dibatalkan" as
 * an error.
 */
class ReportCancelled(
    message: String = "Perhitungan laporan dibatalkan",
) : Exception(message)

/**
 * Handle that stops a report read between two database pages.
 *
 * The engine call blocks inside SQLite and has no suspension point, so a
 * coroutine cancellation cannot reach it. The screen keeps this handle for the
 * call in flight and cancels it when the filter changes or the screen closes.
 * A handle is only ever cancelled, never reused; the next read asks for a new
 * one through [ReportEngine.newCancelHandle].
 */
interface ReportCancelHandle {
    fun cancel()
}

/**
 * Report maths, implemented by the Rust engine in the app module.
 *
 * Calls may be expensive: implementations must run them off the main thread.
 */
interface ReportEngine {
    fun periodBounds(period: ReportPeriod): PeriodBounds

    /**
     * Reads [dbPath] read-only for the window Kotlin already decided.
     *
     * The engine must not recompute the window from a period; it puts
     * [bounds] straight into the `WHERE` and the accumulators.
     */
    fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
    ): ReportResult

    /**
     * Creates a handle for the next read.
     *
     * The default is a no-op handle so a test double that does not model
     * cancellation keeps working; the Rust engine returns a real flag.
     */
    fun newCancelHandle(): ReportCancelHandle = object : ReportCancelHandle {
        override fun cancel() = Unit
    }

    /**
     * Same result as [summarizeFromDbBounds], but stops between pages once
     * [cancel] is cancelled.
     *
     * A cancelled read throws [ReportFailure]; it never returns half a period.
     * The default ignores cancellation, which is what an engine without a
     * native reader can do; the Rust engine overrides it.
     */
    fun summarizeFromDbBoundsCancellable(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
        cancel: ReportCancelHandle,
    ): ReportResult = summarizeFromDbBounds(dbPath, bounds, hiddenProductIds)
}
