package id.warung.monitor.feature.order.ui

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One-day picker for the "Tgl pesanan" row on the Create order form.
 *
 * The Material picker only deals in UTC millis at the start of a day, so the
 * conversion happens in one place. The caller turns the picked [LocalDate]
 * into the order instant in the store's zone; nothing here reads the clock.
 *
 * Future days are not selectable: a sales order is booked on a day that has
 * already happened, and a future `created_at` would land outside the report
 * range the cashier can pick.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrderDatePickerDialog(
    initialDay: LocalDate,
    latestDay: LocalDate,
    onDismiss: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initialDay
            .atStartOfDay(ZoneId.of("UTC"))
            .toInstant()
            .toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                utcTimeMillis <= latestDay.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()

            override fun isSelectableYear(year: Int): Boolean = year <= latestDay.year
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("order-date-confirm"),
                onClick = {
                    state.selectedDateMillis?.let { millis ->
                        onPick(
                            Instant.ofEpochMilli(millis)
                                .atZone(ZoneId.of("UTC"))
                                .toLocalDate(),
                        )
                    }
                    onDismiss()
                },
            ) {
                Text("Pilih")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        },
    ) {
        DatePicker(state = state, modifier = Modifier.testTag("order-date-picker"))
    }
}
