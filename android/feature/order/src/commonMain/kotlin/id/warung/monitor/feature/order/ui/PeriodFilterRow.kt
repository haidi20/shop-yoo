package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.dateFromPickerMillis
import id.warung.monitor.feature.order.domain.datePickerMillis
import id.warung.monitor.feature.order.domain.formatIndonesianDayMonth

internal val REPORT_PERIOD_OPTIONS = listOf(
    ReportPreset.Today to "Hari ini",
    ReportPreset.Week to "Minggu ini",
    ReportPreset.Month to "Bulan ini",
    ReportPreset.Range to "Rentang",
)

internal val PURCHASE_PERIOD_OPTIONS = listOf(
    ReportPreset.Today to "Hari ini",
    ReportPreset.Week to "Minggu ini",
    ReportPreset.Month to "Bulan ini",
    ReportPreset.All to "Semua",
    ReportPreset.Range to "Pilih",
)

/** Period chips shared by Laporan and Pembelian, with one date-range picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PeriodFilterRow(
    state: ReportPeriodState,
    colors: OrderColors,
    options: List<Pair<ReportPreset, String>>,
    onChange: (ReportPeriodState) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    var rangeError by rememberSaveable { mutableStateOf<String?>(null) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("$tagPrefix-filter-row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (preset, label) ->
            val selected = state.preset == preset
            val rangeChosen =
                preset == ReportPreset.Range && state.start != null && state.end != null
            FilterChip(
                selected = selected,
                onClick = {
                    when {
                        preset == ReportPreset.Range -> picking = true
                        selected -> Unit
                        else -> onChange(state.copy(preset = preset))
                    }
                },
                label = {
                    Text(
                        if (rangeChosen) {
                            "${formatIndonesianDayMonth(state.start)}-${
                                formatIndonesianDayMonth(state.end)
                            }"
                        } else {
                            label
                        },
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = colors.card,
                    labelColor = colors.textSecondary,
                    selectedContainerColor = colors.accent,
                    selectedLabelColor = colors.onAccent,
                ),
                modifier = Modifier.testTag("$tagPrefix-filter-${preset.name}"),
            )
        }
    }
    if (picking) {
        val initialStart = state.start?.let(::datePickerMillis)
        val initialEnd = state.end?.let(::datePickerMillis)
        val picker = rememberDateRangePickerState(
            initialSelectedStartDateMillis = initialStart,
            initialSelectedEndDateMillis = initialEnd,
        )
        DatePickerDialog(
            onDismissRequest = {
                picking = false
                rangeError = null
            },
            confirmButton = {
                TextButton(
                    enabled = picker.selectedStartDateMillis != null &&
                        picker.selectedEndDateMillis != null,
                    modifier = Modifier.testTag("$tagPrefix-range-confirm"),
                    onClick = {
                        val start = picker.selectedStartDateMillis
                        val end = picker.selectedEndDateMillis
                        if (start != null && end != null) {
                            val startDay = dateFromPickerMillis(start)
                            val endDay = dateFromPickerMillis(end)
                            if (rangeTooLong(startDay, endDay)) {
                                rangeError = "Rentang maksimal 1 tahun"
                            } else {
                                onChange(
                                    state.copy(
                                        preset = ReportPreset.Range,
                                        start = startDay,
                                        end = endDay,
                                    ),
                                )
                                rangeError = null
                                picking = false
                            }
                        }
                    },
                ) {
                    val start = picker.selectedStartDateMillis
                    val end = picker.selectedEndDateMillis
                    Text(
                        if (start != null && end != null) {
                            "Pilih ${formatIndonesianDayMonth(dateFromPickerMillis(start))}-${
                                formatIndonesianDayMonth(dateFromPickerMillis(end))
                            }"
                        } else {
                            "Pilih rentang"
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        picking = false
                        rangeError = null
                    },
                    modifier = Modifier.testTag("$tagPrefix-range-cancel"),
                ) { Text("Batal") }
            },
        ) {
            Column {
                DateRangePicker(
                    state = picker,
                    modifier = Modifier.testTag("$tagPrefix-range-picker"),
                    showModeToggle = false,
                )
                rangeError?.let { message ->
                    Text(
                        text = message,
                        color = colors.accent,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .padding(horizontal = 24.dp, vertical = 4.dp)
                            .testTag("$tagPrefix-range-error"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReportStatCard(
    colors: OrderColors,
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.card)
            .padding(14.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = label, color = colors.textSecondary, fontSize = 13.sp)
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
