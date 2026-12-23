package id.warung.monitor.feature.order.ui

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
 * Any calendar day can be picked, including a future day: the cashier may book
 * an order ahead of time, and the report range is not used to constrain the
 * order date.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrderDatePickerDialog(
    initialDay: LocalDate,
    onDismiss: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initialDay
            .atStartOfDay(ZoneId.of("UTC"))
            .toInstant()
            .toEpochMilli(),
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
