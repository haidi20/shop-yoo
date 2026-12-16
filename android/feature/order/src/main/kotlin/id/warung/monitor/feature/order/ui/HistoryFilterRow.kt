package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import id.warung.monitor.feature.order.domain.HistoryFilter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One chip per [HistoryFilter], selected by [selected], plus the date chip
 * that opens a date picker and filters the list to one day.
 *
 * Shared by Home and the history screen so both offer the same ranges and
 * test tags. The tags are `history-filter-<enum name>`. The row scrolls
 * horizontally instead of wrapping: on a narrow screen the last chip stays on
 * the same line and is reached by swiping, so the list below never gets pushed
 * down by a second chip row.
 *
 * [date] is the day picked for [HistoryFilter.Date]; [onDateChange] receives
 * the picker's choice. Once a date is picked the chip is selected and shows
 * that date instead of its placeholder.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryFilterRow(
    selected: HistoryFilter,
    onSelect: (HistoryFilter) -> Unit,
    date: LocalDate? = null,
    onDateChange: (LocalDate) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var picking by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("history-filter-row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HistoryFilter.entries.forEach { option ->
            FilterChip(
                selected = selected == option,
                onClick = {
                    if (option == HistoryFilter.Date) picking = true else onSelect(option)
                },
                label = {
                    Text(
                        if (option == HistoryFilter.Date && date != null) {
                            date.format(DATE_LABEL)
                        } else {
                            option.label
                        },
                    )
                },
                modifier = Modifier.testTag("history-filter-${option.name}"),
            )
        }
    }
    if (picking) {
        // The Material date picker works in UTC millis at the start of the day.
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date?.atStartOfDay(ZoneId.of("UTC"))
                ?.toInstant()?.toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { millis ->
                            val day = Instant.ofEpochMilli(millis)
                                .atZone(ZoneId.of("UTC")).toLocalDate()
                            onDateChange(day)
                            onSelect(HistoryFilter.Date)
                        }
                        picking = false
                    },
                    modifier = Modifier.testTag("history-date-confirm"),
                ) {
                    Text("Pilih")
                }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text("Batal") }
            },
        ) {
            DatePicker(
                state = state,
                modifier = Modifier.testTag("history-date-picker"),
            )
        }
    }
}

private val DATE_LABEL: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.forLanguageTag("id-ID"))
