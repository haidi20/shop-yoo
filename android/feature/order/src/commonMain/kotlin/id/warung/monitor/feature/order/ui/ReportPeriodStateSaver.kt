package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.saveable.listSaver
import id.warung.monitor.feature.order.domain.ReportPreset
import kotlinx.datetime.LocalDate

/**
 * Saves [ReportPeriodState] across configuration changes and process death.
 *
 * Dates are stored as epoch days so the state survives without a Parcelable.
 */
val ReportPeriodStateSaver = listSaver<ReportPeriodState, Long>(
    save = { state ->
        listOf(
            state.preset.ordinal.toLong(),
            state.start?.toEpochDays() ?: Long.MIN_VALUE,
            state.end?.toEpochDays() ?: Long.MIN_VALUE,
        )
    },
    restore = ::restoreReportPeriodState,
)

/**
 * Rebuilds the period from a saved list.
 *
 * A saved ordinal can be stale after an enum rename or a corrupt bundle, so an
 * unknown value falls back to the default period instead of crashing the
 * screen on restore.
 */
internal fun restoreReportPeriodState(values: List<Long>): ReportPeriodState {
    val preset = values.getOrNull(0)
        ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }
        ?.toInt()
        ?.let { ordinal -> ReportPreset.entries.getOrNull(ordinal) }
        ?: ReportPeriodState().preset
    val start = values.getOrNull(1)
        ?.takeIf { it != Long.MIN_VALUE }
        ?.let(LocalDate::fromEpochDays)
    val end = values.getOrNull(2)
        ?.takeIf { it != Long.MIN_VALUE }
        ?.let(LocalDate::fromEpochDays)
    return ReportPeriodState(preset = preset, start = start, end = end)
}
