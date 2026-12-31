package id.warung.shop.shared.spike

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Phase0SpikeScreen(
    rustStatus: String,
    /**
     * Opens "Pindahkan data". Null on a platform whose shell has not wired the
     * screen yet, so the probe stays usable on its own.
     */
    onOpenTransfer: (() -> Unit)? = null,
    /**
     * Opens the shared order shell (Home, form, history, settings, report).
     * Null on a platform that has not wired it yet.
     */
    onOpenOrders: (() -> Unit)? = null,
) {
    var databaseStatus by remember { mutableStateOf("Menjalankan probe Room...") }
    var note by rememberSaveable { mutableStateOf("") }
    var selectedDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    val decodedImageProbe: ImageBitmap? = remember {
        runCatching { byteArrayOf().decodeToImageBitmap() }.getOrNull()
    }
    val navigationState = rememberNavigationEventState(
        currentInfo = NavigationEventInfo.None,
    )

    NavigationBackHandler(
        state = navigationState,
        isBackEnabled = showDatePicker,
        onBackCompleted = { showDatePicker = false },
    )

    LaunchedEffect(Unit) {
        databaseStatus = withContext(Dispatchers.Default) {
            runCatching { runProbeDatabaseRoundTrip(probeDatabasePath()) }
                .fold(
                    onSuccess = { it },
                    onFailure = { "Room KMP gagal: ${it.message}" },
                )
        }
        println("SHOPYOO_PHASE0_DB $databaseStatus")
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0B0B0B),
            contentColor = Color(0xFFF5F5F5),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text("Invois — Phase 0", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(16.dp))
                Text("Compose Multiplatform: OK")
                Spacer(Modifier.height(8.dp))
                Text(databaseStatus)
                Spacer(Modifier.height(8.dp))
                Text(rustStatus)
                Spacer(Modifier.height(16.dp))
                Text("CMP API probe: DatePicker, rememberSaveable, ikon, ImageBitmap, NavigationBackHandler")
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(onClick = { showDatePicker = true }) {
                        Icon(Icons.Filled.DateRange, contentDescription = null)
                        Spacer(Modifier.height(0.dp))
                        Text("Pilih tanggal")
                    }
                }
                if (onOpenTransfer != null) {
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onOpenTransfer,
                        modifier = Modifier.testTag("open-lan-transfer"),
                    ) {
                        Text("Pindahkan data")
                    }
                }
                if (onOpenOrders != null) {
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onOpenOrders,
                        modifier = Modifier.testTag("open-orders"),
                    ) {
                        Text("Buka Invois")
                    }
                }
                Text("Tanggal terpilih: ${selectedDateMillis ?: "belum ada"}")
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Catatan") },
                )
                if (decodedImageProbe != null) {
                    Text("ImageBitmap OK: ${decodedImageProbe.width}x${decodedImageProbe.height}")
                }
            }
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = selectedDateMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        selectedDateMillis = datePickerState.selectedDateMillis
                        showDatePicker = false
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Batal")
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }
}
