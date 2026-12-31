package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportCancelled
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.toUserMessage
import kotlinx.coroutines.CancellationException

/**
 * Holds the cancel handle of the report read in flight.
 *
 * [replace] cancels the handle it held: a read that is still walking pages
 * after the filter changed must not keep the database busy or land on screen.
 * A handle is used once, so the newer read always gets a fresh one.
 */
class ReportCancelHandleHolder {
    private var current: ReportCancelHandle? = null

    /** Cancels the previous read, then keeps [next] for the read starting now. */
    fun replace(next: ReportCancelHandle?) {
        current?.cancel()
        current = next
    }

    /** Cancels the read in flight; called when the screen closes. */
    fun cancelCurrent() {
        current?.cancel()
        current = null
    }
}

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
    /**
     * The read was stopped because the cashier moved to another period.
     *
     * Not a failure: the newer read is already running and owns the screen.
     */
    data object Cancelled : ReportLoadState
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
    cancel: ReportCancelHandle? = null,
): ReportLoadState {
    if (repository == null) return ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON)
    if (dbPath == null) return ReportLoadState.Unavailable(REPORT_NO_DB_REASON)
    return try {
        // The window is decided here, once per tab, and handed to the engine
        // verbatim: Rust never re-derives the `WHERE` from a period.
        val transactionsBounds = repository.periodBounds(transactionsPeriod)
            ?: return ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON)
        // A handle is made per read: the engine only ever cancels a token, it
        // never resets one, so a reused token would abort the next call too.
        val handle = cancel ?: repository.newCancelHandle()
        val result = if (handle == null) {
            repository.summarizeFromDbBounds(dbPath, transactionsBounds, hiddenProductIds)
        } else {
            repository.summarizeFromDbBoundsCancellable(
                dbPath,
                transactionsBounds,
                hiddenProductIds,
                handle,
            )
        } ?: return ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON)
        val products = if (productsPeriod == transactionsPeriod) {
            result.products
        } else {
            val productsBounds = repository.periodBounds(productsPeriod)
            if (productsBounds == null) {
                result.products
            } else if (handle == null) {
                repository.summarizeFromDbBounds(dbPath, productsBounds, hiddenProductIds)
                    ?.products
                    ?: result.products
            } else {
                repository.summarizeFromDbBoundsCancellable(
                    dbPath,
                    productsBounds,
                    hiddenProductIds,
                    handle,
                )
                    ?.products
                    ?: result.products
            }
        }
        ReportLoadState.Ready(result.copy(products = products))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (cancelled: ReportCancelled) {
        ReportLoadState.Cancelled
    } catch (error: Exception) {
        ReportLoadState.Failed(error.toUserMessage("Laporan gagal dihitung"))
    }
}
