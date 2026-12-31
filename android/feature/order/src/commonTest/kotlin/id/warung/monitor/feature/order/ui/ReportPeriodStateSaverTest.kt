package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.domain.ReportPreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate

class ReportPeriodStateSaverTest {

    @Test
    fun every_preset_survives_a_save_and_restore_round_trip() {
        val original = ReportPeriodState(
            preset = ReportPreset.Range,
            start = LocalDate(2026, 12, 1),
            end = LocalDate(2026, 12, 30),
        )

        assertEquals(original, restoreReportPeriodState(save(original)))
    }

    @Test
    fun a_stale_or_out_of_range_ordinal_falls_back_to_the_default_period() {
        assertEquals(
            ReportPeriodState().preset,
            restoreReportPeriodState(listOf(9_999L)).preset,
        )
        assertEquals(
            ReportPeriodState().preset,
            restoreReportPeriodState(listOf(Long.MIN_VALUE)).preset,
        )
    }

    @Test
    fun a_truncated_bundle_restores_defaults_instead_of_crashing() {
        val restored = restoreReportPeriodState(emptyList())

        assertEquals(ReportPeriodState(), restored)
        assertNull(restored.start)
        assertNull(restored.end)
    }

    private fun save(state: ReportPeriodState): List<Long> = listOf(
        state.preset.ordinal.toLong(),
        state.start?.toEpochDays() ?: Long.MIN_VALUE,
        state.end?.toEpochDays() ?: Long.MIN_VALUE,
    )
}
