package id.warung.monitor.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.warung.monitor.feature.settings.domain.BackupFrequency
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupState
import id.warung.monitor.feature.settings.domain.GoogleDriveConflict
import id.warung.monitor.feature.settings.domain.GoogleDriveDevice
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

private val BackupTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.forLanguageTag("id-ID"))

private const val MaxVisibleConflicts = 20
private const val MaxDeviceLabelLength = 40

private val CopyErrorIcon: ImageVector = ImageVector.Builder(
    name = "CopyError",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(16f, 1f)
        horizontalLineTo(4f)
        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
        verticalLineToRelative(14f)
        horizontalLineToRelative(2f)
        verticalLineTo(3f)
        horizontalLineToRelative(12f)
        verticalLineTo(1f)
        close()
        moveTo(19f, 5f)
        horizontalLineTo(8f)
        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
        verticalLineToRelative(14f)
        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
        horizontalLineToRelative(11f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
        verticalLineTo(7f)
        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
        close()
        moveTo(19f, 21f)
        horizontalLineTo(8f)
        verticalLineTo(7f)
        horizontalLineToRelative(11f)
        verticalLineToRelative(14f)
        close()
    }
}.build()

/**
 * Stateless Google Drive sync and backup screen.
 *
 * Login is optional: the copy makes clear that the register keeps working
 * offline and only sync/backup needs a Google account. Width, not orientation,
 * caps the form at 560 dp so the screen stays readable on tablets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    state: GoogleDriveBackupState,
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSyncNow: () -> Unit,
    onBackupNow: () -> Unit,
    onSetFrequency: (BackupFrequency) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetDeviceLabel: (String) -> Unit,
    onCopyError: (String) -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var confirmingDisconnect by rememberSaveable { mutableStateOf(false) }
    var labelDraft by remember(state.currentDeviceId, state.deviceLabel) {
        mutableStateOf(state.deviceLabel)
    }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onDismissMessage()
    }

    Scaffold(
        modifier = modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Sinkronisasi & Backup Google Drive") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("backup-back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .align(Alignment.TopCenter)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.loading) {
                    CircularProgressIndicator(modifier = Modifier.testTag("backup-loading"))
                    return@Column
                }

                if (!state.configured) {
                    NotConfiguredCard()
                }

                AccountCard(
                    state = state,
                    onConnect = onConnect,
                    onRequestDisconnect = { confirmingDisconnect = true },
                )

                if (state.lastError != null) {
                    ErrorCard(
                        message = state.lastError,
                        onCopy = {
                            onCopyError(state.lastError)
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Error disalin ke clipboard")
                            }
                        },
                        onDismiss = onDismissMessage,
                    )
                }

                ActionCard(
                    state = state,
                    onSyncNow = onSyncNow,
                    onBackupNow = onBackupNow,
                )

                ScheduleCard(
                    state = state,
                    onSetFrequency = onSetFrequency,
                    onSetEnabled = onSetEnabled,
                    onSetWifiOnly = onSetWifiOnly,
                )

                SyncInfoCard()

                DevicesCard(
                    state = state,
                    labelDraft = labelDraft,
                    onLabelDraftChange = { labelDraft = it.take(MaxDeviceLabelLength) },
                    onSaveLabel = { onSetDeviceLabel(labelDraft.trim()) },
                )

                ConflictsCard(conflicts = state.conflicts)

                PrivacyCard()

                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (confirmingDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmingDisconnect = false },
            title = { Text("Putuskan akun Google?") },
            text = {
                Text(
                    "Sinkronisasi dan backup otomatis berhenti. Token serta checkpoint " +
                        "di HP ini dihapus, tetapi data lokal dan file di Google Drive tetap ada.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingDisconnect = false
                        onDisconnect()
                    },
                    modifier = Modifier.testTag("backup-disconnect-confirm"),
                ) {
                    Text("Putuskan akun")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDisconnect = false }) {
                    Text("Batal")
                }
            },
        )
    }
}

@Composable
private fun NotConfiguredCard() {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("backup-not-configured"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("Google Drive belum dikonfigurasi", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Build ini tidak memiliki OAuth client Android. Tambahkan " +
                    "google-oauth.properties saat build rilis untuk mengaktifkan login.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun AccountCard(
    state: GoogleDriveBackupState,
    onConnect: () -> Unit,
    onRequestDisconnect: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().testTag("backup-account-card")) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Akun Google", style = MaterialTheme.typography.titleSmall)
            Text(
                text = accountHeadline(state),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("backup-account-status"),
            )
            Text(
                text = accountDetail(state),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.configured) {
                if (state.connected && state.needsReauth) {
                    Button(
                        onClick = onConnect,
                        enabled = state.canConnect,
                        modifier = Modifier.fillMaxWidth().testTag("backup-connect"),
                    ) {
                        Text("Hubungkan ulang akun Google")
                    }
                } else if (!state.connected) {
                    Button(
                        onClick = onConnect,
                        enabled = state.canConnect,
                        modifier = Modifier.fillMaxWidth().testTag("backup-connect"),
                    ) {
                        Text("Hubungkan akun Google")
                    }
                }
                if (state.connected) {
                    OutlinedButton(
                        onClick = onRequestDisconnect,
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().testTag("backup-disconnect"),
                    ) {
                        Text("Putuskan akun")
                    }
                }
            }
            Text(
                text = "Terakhir sinkron: ${formatBackupTime(state.lastSyncAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("backup-last-sync"),
            )
            Text(
                text = "Terakhir backup: ${formatBackupTime(state.lastBackupAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("backup-last-backup"),
            )
        }
    }
}

private fun accountHeadline(state: GoogleDriveBackupState): String = when {
    !state.configured -> "Belum dikonfigurasi"
    state.needsReauth -> "Perlu hubungkan ulang"
    state.connected -> state.email ?: "Akun Google terhubung"
    else -> "Belum terhubung"
}

private fun accountDetail(state: GoogleDriveBackupState): String = when {
    !state.configured -> "Login Google tidak tersedia di build ini."
    state.needsReauth -> "Sesi Google sudah tidak berlaku. Hubungkan ulang agar sinkronisasi berjalan lagi."
    state.connected -> "Semua HP yang memakai akun Google ini berbagi data di folder ShopYoo."
    else -> "Login hanya diperlukan untuk sync dan backup. Aplikasi tetap berjalan offline tanpa akun."
}

@Composable
private fun ErrorCard(
    message: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    var copied by remember(message) { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).testTag("backup-error"),
                )
                IconButton(
                    onClick = {
                        onCopy()
                        copied = true
                    },
                    modifier = Modifier.testTag("backup-error-copy"),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Filled.Check else CopyErrorIcon,
                        contentDescription = if (copied) "Error disalin" else "Salin pesan error",
                    )
                }
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("backup-error-dismiss"),
            ) {
                Text("Tutup")
            }
        }
    }
}

@Composable
private fun ActionCard(
    state: GoogleDriveBackupState,
    onSyncNow: () -> Unit,
    onBackupNow: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onSyncNow,
            enabled = state.canSync,
            modifier = Modifier.fillMaxWidth().testTag("backup-sync-now"),
        ) {
            Text(if (state.syncing) "Menyinkronkan…" else "Sinkronkan sekarang")
        }
        OutlinedButton(
            onClick = onBackupNow,
            enabled = state.canBackup,
            modifier = Modifier.fillMaxWidth().testTag("backup-backup-now"),
        ) {
            Text(if (state.backingUp) "Membuat backup…" else "Backup sekarang")
        }
        Text(
            text = "Sinkronisasi berjalan otomatis setelah perubahan lokal dan saat aplikasi " +
                "dibuka. Backup manual tetap bisa dilakukan kapan saja.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ScheduleCard(
    state: GoogleDriveBackupState,
    onSetFrequency: (BackupFrequency) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().testTag("backup-schedule-card")) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Backup otomatis", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Jadwal berjalan sekitar jam 02:00 waktu perangkat. WorkManager dapat " +
                    "menggeser waktu bila perangkat sedang tidur.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BackupToggleRow(
                title = "Aktifkan backup otomatis",
                tag = "backup-enabled",
                checked = state.backupEnabled,
                enabled = state.configured,
                onCheckedChange = onSetEnabled,
            )
            BackupToggleRow(
                title = "Hanya saat Wi-Fi",
                tag = "backup-wifi-only",
                checked = state.wifiOnly,
                enabled = state.configured,
                onCheckedChange = onSetWifiOnly,
            )
            Text(
                text = "Frekuensi",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 4.dp),
            )
            BackupFrequency.entries.forEach { frequency ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = frequency == state.backupFrequency,
                            enabled = state.configured,
                            role = Role.RadioButton,
                            onClick = { onSetFrequency(frequency) },
                        )
                        .testTag("backup-frequency-${frequency.name.lowercase()}")
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = frequency == state.backupFrequency,
                        onClick = null,
                        enabled = state.configured,
                    )
                    Text(
                        text = frequency.label,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
            Text(
                text = "Hanya 12 file backup terbaru di folder ShopYoo/Backup yang dipertahankan.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BackupToggleRow(
    title: String,
    tag: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .testTag(tag)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SyncInfoCard() {
    Card(modifier = Modifier.fillMaxWidth().testTag("backup-sync-info-card")) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Sinkronisasi dua arah", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Perubahan lokal diunggah otomatis setelah jeda ±5 detik, lalu ditarik " +
                    "saat aplikasi dibuka dan sekitar setiap 15 menit ketika online.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Data perubahan antarperangkat disimpan di folder ShopYoo/Sync. " +
                    "Perubahan yang lebih lama dari 60 hari dipangkas; tombstone tetap disimpan.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DevicesCard(
    state: GoogleDriveBackupState,
    labelDraft: String,
    onLabelDraftChange: (String) -> Unit,
    onSaveLabel: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().testTag("backup-devices-card")) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Perangkat", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = labelDraft,
                    onValueChange = onLabelDraftChange,
                    label = { Text("Nama HP ini") },
                    singleLine = true,
                    enabled = state.configured && !state.busy,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier.weight(1f).testTag("backup-device-label"),
                )
                TextButton(
                    onClick = onSaveLabel,
                    enabled = state.configured &&
                        !state.busy &&
                        labelDraft.trim().isNotEmpty() &&
                        labelDraft.trim() != state.deviceLabel.trim(),
                    modifier = Modifier.testTag("backup-device-label-save"),
                ) {
                    Text("Simpan")
                }
            }
            Text(
                text = "Nama ini hanya tampil di daftar perangkat; nama di Google Drive tidak berubah.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.devices.isEmpty()) {
                Text(
                    text = "Belum ada perangkat tersinkron.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("backup-devices-empty"),
                )
            } else {
                state.devices.forEach { device ->
                    DeviceRow(device)
                }
            }
            Text(
                text = "Daftar ini hanya informasi. Untuk mencabut akses HP lain, buka pengaturan " +
                    "Akun Google di browser.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DeviceRow(device: GoogleDriveDevice) {
    val subtitle = buildString {
        if (device.isCurrent) append("HP ini • ")
        append("Terakhir sinkron: ")
        append(formatBackupTime(device.lastSyncedAt))
    }
    Column(
        modifier = Modifier.fillMaxWidth().testTag("backup-device-${device.id}"),
    ) {
        Text(
            text = device.label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConflictsCard(conflicts: List<GoogleDriveConflict>) {
    Card(modifier = Modifier.fillMaxWidth().testTag("backup-conflicts-card")) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Konflik 60 hari terakhir • ${conflicts.size}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.testTag("backup-conflict-count"),
            )
            Text(
                text = "Konflik diselesaikan otomatis: data dengan waktu perubahan terbaru " +
                    "menang, lalu ID perangkat sebagai penentu.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (conflicts.isEmpty()) {
                Text(
                    text = "Tidak ada konflik.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("backup-conflicts-empty"),
                )
            } else {
                conflicts.take(MaxVisibleConflicts).forEach { conflict ->
                    ConflictRow(conflict)
                }
                if (conflicts.size > MaxVisibleConflicts) {
                    Text(
                        text = "Masih ada ${conflicts.size - MaxVisibleConflicts} konflik lain.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConflictRow(conflict: GoogleDriveConflict) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            text = "${tableLabel(conflict.tableName)} • ${conflict.rowKey}",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Menang: ${conflictWinnerLabel(conflict.winner)} • " +
                "Lokal ${formatBackupTime(conflict.localUpdatedAt)} • " +
                "Remote ${formatBackupTime(conflict.remoteUpdatedAt)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PrivacyCard() {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("backup-privacy-warning"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text("Peringatan privasi", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "File backup berisi data pelanggan (pesanan, katalog, dan pengaturan " +
                    "toko). File disimpan di Google Drive akun Anda; jangan bagikan folder " +
                    "ShopYoo/Backup. Enkripsi kata sandi belum tersedia.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun formatBackupTime(epochMillis: Long?): String {
    if (epochMillis == null || epochMillis <= 0L) return "Belum pernah"
    return Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(BackupTimeFormatter)
}

private fun conflictWinnerLabel(winner: String): String = when (winner.lowercase()) {
    "remote" -> "Data remote"
    "local" -> "Data lokal"
    else -> winner
}

private fun tableLabel(tableName: String): String = when (tableName) {
    "orders" -> "Pesanan"
    "order_items" -> "Item pesanan"
    "catalog_products" -> "Produk katalog"
    "payment_methods" -> "Metode pembayaran"
    "store_settings" -> "Pengaturan toko"
    else -> tableName
}
