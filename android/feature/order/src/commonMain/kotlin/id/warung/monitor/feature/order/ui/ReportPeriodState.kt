package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.domain.REPORT_MAX_RANGE_DAYS
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import kotlinx.datetime.LocalDate
import kotlin.time.Clock

/**
 * Filter state of one tab.
 *
 * Each tab keeps its own instance, so changing the period on Transactions
 * never changes Products (see `docs/laporan-ux.md` section 7).
 */
data class ReportPeriodState(
    val preset: ReportPreset = ReportPreset.Today,
    val start: LocalDate? = null,
    val end: LocalDate? = null,
)

/**
 * Whether an inclusive day range is longer than the report cap.
 *
 * The count is inclusive (`1 Jan`..`1 Jan` is one day), so a leap year of
 * 366 days is allowed and 367 is refused, matching the Rust backstop.
 */
internal fun rangeTooLong(start: LocalDate, end: LocalDate): Boolean =
    if (end < start) false else end.toEpochDays() - start.toEpochDays() + 1 > REPORT_MAX_RANGE_DAYS

/** One period request, judged in the store zone by the Rust engine. */
fun ReportPeriodState.toPeriod(
    zoneId: String,
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
): ReportPeriod = ReportPeriod(
    preset = preset,
    startEpochDay = start?.toEpochDays(),
    endEpochDay = end?.toEpochDays(),
    zoneId = zoneId,
    nowMillis = nowMillis,
)
