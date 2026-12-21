package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.toUserMessage
import kotlinx.coroutines.CancellationException

/**
 * What the Report screen knows right now.
 *
 * [Ready] with an empty result is different from [Unavailable] or [Failed]:
 * the first means "no data in this period", the others mean "no answer".
 */
sealed interface ReportLoadState {
    data object Loading : ReportLoadState
    data class Ready(val result: ReportResult) : ReportLoadState
    /**
     * A newer period is being computed while [result] stays on screen.
     *
     * Replacing the content with [Loading] made the report blink on every
     * filter tap; keeping the last answer lets the UI show a thin progress
     * line instead.
     */
    data class Refreshing(val result: ReportResult) : ReportLoadState
    data class Failed(val message: String) : ReportLoadState
    data class Unavailable(val reason: String) : ReportLoadState
}

/** The last computed report, if one is on screen, whichever state holds it. */
val ReportLoadState.resultOrNull: ReportResult?
    get() = when (this) {
        is ReportLoadState.Ready -> result
        is ReportLoadState.Refreshing -> result
        else -> null
    }

/** Title shown when the report cannot run at all. */
const val REPORT_UNAVAILABLE_TITLE: String = "Laporan tidak tersedia"

/** Why the report cannot run: the native engine is missing. */
const val REPORT_NO_ENGINE_REASON: String = "Mesin laporan tidak tersedia"

/** Why the report cannot run: the Room database path was not provided. */
const val REPORT_NO_DB_REASON: String = "Lokasi data pesanan tidak diketahui"

/**
 * Reads both tabs for their own periods, or explains why that is impossible.
 *
 * A missing repository or database path is reported, not silently returned:
 * leaving the result `null` made a broken engine look like an empty report.
 */
internal suspend fun loadReport(
    repository: ReportRepository?,
    dbPath: String?,
    transactionsPeriod: ReportPeriod,
    productsPeriod: ReportPeriod,
    hiddenProductIds: Set<String>,
): ReportLoadState {
    if (repository == null) return ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON)
    if (dbPath == null) return ReportLoadState.Unavailable(REPORT_NO_DB_REASON)
    return try {
        // The window is decided here, once per tab, and handed to the engine
        // verbatim: Rust never re-derives the `WHERE` from a period.
        val transactionsBounds = repository.periodBounds(transactionsPeriod)
            ?: return ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON)
        val result = repository
            .summarizeFromDbBounds(dbPath, transactionsBounds, hiddenProductIds)
            ?: return ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON)
        val products = if (productsPeriod == transactionsPeriod) {
            result.products
        } else {
            val productsBounds = repository.periodBounds(productsPeriod)
            if (productsBounds == null) {
                result.products
            } else {
                repository.summarizeFromDbBounds(dbPath, productsBounds, hiddenProductIds)
                    ?.products
                    ?: result.products
            }
        }
        ReportLoadState.Ready(result.copy(products = products))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        ReportLoadState.Failed(error.toUserMessage("Laporan gagal dihitung"))
    }
}
