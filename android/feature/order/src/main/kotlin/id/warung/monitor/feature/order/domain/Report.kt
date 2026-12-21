package id.warung.monitor.feature.order.domain

/**
 * Report types and the engine contract.
 *
 * The maths lives in Rust (`report-engine`, exposed through `core-ffi`); this
 * module only describes the data in Kotlin terms so the UI and its tests never
 * depend on the generated UniFFI binding. The app module provides the FFI
 * implementation of [ReportEngine].
 */
enum class ReportPreset { Today, Week, Month, Range }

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

/** One product line sent to the engine. */
data class ReportItemInput(
    val productId: String,
    val name: String,
    val badgeLabel: String,
    val unitPrice: Long,
    val qty: Int,
    /**
     * Whether the product is counted in the Products tab. The Transactions
     * tab always counts the line.
     */
    val visible: Boolean = true,
)

/** One saved order sent to the engine. */
data class ReportOrderInput(
    val id: Long,
    val createdAt: Long,
    val grandTotal: Long,
    val customerName: String,
    val paymentMethod: String,
    val items: List<ReportItemInput>,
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
 * Report maths, implemented by the Rust engine in the app module.
 *
 * Calls may be expensive: implementations must run them off the main thread.
 */
interface ReportEngine {
    fun periodBounds(period: ReportPeriod): PeriodBounds
    fun summarizeTransactions(period: ReportPeriod, orders: List<ReportOrderInput>): TransactionReport
    fun summarizeProducts(period: ReportPeriod, orders: List<ReportOrderInput>): ProductReport

    /**
     * Reads the database at [dbPath] read-only and returns both tabs.
     *
     * [hiddenProductIds] are catalog products the cashier hid from the
     * Products tab. Implementations must never receive order lists here.
     */
    fun summarizeFromDb(
        dbPath: String,
        period: ReportPeriod,
        hiddenProductIds: Set<String>,
    ): ReportResult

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
}
