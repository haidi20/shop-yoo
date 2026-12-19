package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.saveable.listSaver
import id.warung.monitor.feature.order.domain.ReportPreset
import java.time.LocalDate

/**
 * Saves [ReportPeriodState] across configuration changes and process death.
 *
 * Dates are stored as epoch days so the state survives without a Parcelable.
 */
val ReportPeriodStateSaver = listSaver<ReportPeriodState, Long>(
    save = { state ->
        listOf(
            state.preset.ordinal.toLong(),
            state.start?.toEpochDay() ?: Long.MIN_VALUE,
            state.end?.toEpochDay() ?: Long.MIN_VALUE,
        )
    },
    restore = { values ->
        ReportPeriodState(
            preset = ReportPreset.entries[values[0].toInt()],
            start = values[1].takeIf { it != Long.MIN_VALUE }?.let(LocalDate::ofEpochDay),
            end = values[2].takeIf { it != Long.MIN_VALUE }?.let(LocalDate::ofEpochDay),
        )
    },
)
