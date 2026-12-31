package id.warung.monitor.feature.order.ui

import kotlin.time.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferFormat
import id.warung.monitor.feature.order.domain.TransferLineError
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import kotlinx.coroutines.delay

/** Scope of an export, i.e. which optional sections are checked. */
data class TransferExportScope(
    val full: Boolean = false,
    val includeLogo: Boolean = false,
    val includeDeviceSettings: Boolean = false,
    val includeCameraConfig: Boolean = false,
)

/** State machine of the export sheet. */
sealed interface ExportSheetState {
    data object Idle : ExportSheetState
    data class Ready(val preview: TransferExportPreview?) : ExportSheetState
    data object Saving : ExportSheetState
    data class Saved(val fileName: String, val bytes: Long, val lines: Int) : ExportSheetState
    data object Cancelled : ExportSheetState
    data class Failed(val message: String) : ExportSheetState
}

/** State machine of the import flow, as documented in section 12. */
sealed interface ImportUiState {
    data object Idle : ImportUiState
    data object Picking : ImportUiState
    data object Validating : ImportUiState

    /** The file is valid enough to import; the cashier chooses the policy. */
    data class Preview(
        val fileName: String,
        val preview: TransferPreview,
        val policy: TransferConflictPolicy = TransferConflictPolicy.SkipExisting,
        val confirmText: String = "",
        /**
         * A preview for another policy is being computed. The sheet keeps
         * showing the last counts and only marks the policy busy, so the
         * content never disappears (that read as a blink).
         */
        val policyBusy: Boolean = false,
    ) : ImportUiState

    data class Importing(
        val written: Int,
        val lastLine: Int,
        val insert: Int,
        val replace: Int,
        val planned: Int = 0,
    ) : ImportUiState

    data class Done(val summary: TransferSummary) : ImportUiState
    data class Cancelled(val summary: TransferSummary) : ImportUiState
    data class Failed(val message: String, val partial: TransferSummary? = null) : ImportUiState
}

/** How far the running import has gone, 0..1, or null when unknown. */
val ImportUiState.Importing.fraction: Float?
    get() = if (planned > 0) (written.toFloat() / planned).coerceIn(0f, 1f) else null

/** Confirmation word required by the [TransferConflictPolicy.ReplaceAll] policy. */
const val REPLACE_ALL_CONFIRMATION: String = "GANTI"

/** Chip label of the canonical backup format, spelled out as JSON Lines. */
const val JSONL_CHIP_LABEL: String = "JSON Lines (cadangan)"

/** Explains why the backup is `.jsonl` instead of one `.json` document. */
const val JSONL_HINT: String = "Satu objek JSON per baris, aman untuk impor ulang"

/** Export stamp `2026-12-19-0815`, fixed width so the name sorts by time. */
internal fun exportNameStamp(stamp: LocalDateTime): String = buildString {
    append(stamp.year.toString().padStart(4, '0'))
    append('-')
    append(stamp.month.number.toString().padStart(2, '0'))
    append('-')
    append(stamp.day.toString().padStart(2, '0'))
    append('-')
    append(stamp.hour.toString().padStart(2, '0'))
    append(stamp.minute.toString().padStart(2, '0'))
}

/** MIME type sent to SAF for each export format. */
fun TransferFormat.mimeType(): String = when (this) {
    TransferFormat.Csv -> "text/csv"
    TransferFormat.Jsonl -> "application/x-ndjson"
}

/** Default export file name; JSON Lines never uses the plain `.json` suffix. */
fun defaultExportName(
    format: TransferFormat,
    stamp: LocalDateTime = Clock.System.now()
        .toLocalDateTime(TimeZone.currentSystemDefault()),
): String {
    val extension = when (format) {
        TransferFormat.Csv -> "csv"
        TransferFormat.Jsonl -> "jsonl"
    }
    return "data-warung-${exportNameStamp(stamp)}.$extension"
}

/** Whether the import button may run with the current preview choice. */
fun ImportUiState.Preview.canImport(): Boolean =
    preview.counts.error == 0 &&
        (preview.counts.insert + preview.counts.update) > 0 &&
        (policy != TransferConflictPolicy.ReplaceAll || confirmText == REPLACE_ALL_CONFIRMATION)

/**
 * Bottom sheet for `Ekspor data...`.
 *
 * Kotlin only picks options and the SAF location; Rust counts the rows, writes
 * the file and computes the checksum.
 */
@Composable
fun ExportDataSheet(
    state: ExportSheetState,
    format: TransferFormat,
    scope: TransferExportScope,
    onFormatChange: (TransferFormat) -> Unit,
    onScopeChange: (TransferExportScope) -> Unit,
    onPickLocation: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    colors: OrderColors,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .heightIn(max = 620.dp)
            .verticalScroll(rememberScrollState())
            .testTag("export-sheet"),
    ) {
        SheetTitle(title = "Ekspor data", colors = colors)
        Text(
            text = "Data warung pada periode laporan yang sedang aktif.",
            color = colors.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        SectionLabel(text = "Format", colors = colors)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FormatChip(
                label = "CSV (untuk Excel)",
                selected = format == TransferFormat.Csv,
                tag = "export-format-csv",
                colors = colors,
                onClick = { onFormatChange(TransferFormat.Csv) },
            )
            FormatChip(
                label = JSONL_CHIP_LABEL,
                selected = format == TransferFormat.Jsonl,
                tag = "export-format-jsonl",
                colors = colors,
                onClick = { onFormatChange(TransferFormat.Jsonl) },
            )
        }
        if (format == TransferFormat.Csv) {
            Hint(
                text = "CSV hanya untuk dibaca di Excel dan tidak bisa diimpor ulang.",
                colors = colors,
            )
        } else {
            Hint(text = JSONL_HINT, colors = colors)
        }

        SectionLabel(text = "Isi", colors = colors)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FormatChip(
                label = "Data warung",
                selected = !scope.full,
                tag = "export-scope-default",
                colors = colors,
                onClick = { onScopeChange(TransferExportScope()) },
            )
            FormatChip(
                label = "Cadangan lengkap",
                selected = scope.full,
                tag = "export-scope-full",
                colors = colors,
                onClick = { onScopeChange(TransferExportScope(full = true)) },
            )
        }
        if (scope.full) {
            ScopeCheck(
                label = "Sertakan logo toko",
                checked = scope.includeLogo,
                tag = "export-include-logo",
                colors = colors,
                onChange = { onScopeChange(scope.copy(includeLogo = it)) },
            )
            ScopeCheck(
                label = "Sertakan setelan perangkat",
                checked = scope.includeDeviceSettings,
                tag = "export-include-device",
                colors = colors,
                onChange = { onScopeChange(scope.copy(includeDeviceSettings = it)) },
            )
            ScopeCheck(
                label = "Sertakan konfigurasi kamera & meja",
                checked = scope.includeCameraConfig,
                tag = "export-include-camera",
                colors = colors,
                onChange = { onScopeChange(scope.copy(includeCameraConfig = it)) },
            )
        }
        Text(
            text = "Riwayat sinkron (outbox) dan log meja tidak pernah ikut.",
            color = colors.textSecondary,
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 4.dp),
        )

        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 12.dp))
        when (state) {
            ExportSheetState.Idle, is ExportSheetState.Ready -> {
                val preview = (state as? ExportSheetState.Ready)?.preview
                Text(
                    text = preview?.let {
                        "${formatCount(it.orders)} pesanan · " +
                            "${formatCount(it.purchases)} pembelian · " +
                            "${formatCount(it.products)} produk · " +
                            "±${formatBytes(it.estimatedBytes)}"
                    } ?: "Menghitung isi berkas...",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("export-preview-text"),
                )
            }
            ExportSheetState.Saving -> {
                val feedback = transferFeedback(rememberTransferElapsed(running = true))
                if (feedback.showIndicator) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().testTag("export-progress"),
                        color = colors.accent,
                        trackColor = colors.divider,
                    )
                    Hint(text = "Menulis berkas...", colors = colors)
                }
            }
            is ExportSheetState.Saved -> {
                ResultBox(
                    title = "Tersimpan: ${state.fileName}",
                    detail = "${formatBytes(state.bytes)} · ${formatCount(state.lines)} baris",
                    colors = colors,
                    tag = "export-saved",
                )
            }
            ExportSheetState.Cancelled -> {
                ResultBox(
                    title = "Ekspor dibatalkan",
                    detail = "Ekspor dihentikan; berkas yang terlanjur dibuat mungkin belum lengkap.",
                    colors = colors,
                    tag = "export-cancelled",
                )
            }
            is ExportSheetState.Failed -> {
                ResultBox(
                    title = "Gagal menyimpan",
                    detail = state.message,
                    colors = colors,
                    tag = "export-failed",
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            if (state is ExportSheetState.Saving) {
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("export-cancel"),
                ) {
                    Text("Batalkan")
                }
            } else {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("export-close"),
                ) {
                    Text("Tutup")
                }
            }
            if (state !is ExportSheetState.Saved) {
                Button(
                    onClick = onPickLocation,
                    enabled = state !is ExportSheetState.Saving,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("export-pick-location"),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) { Text("Pilih lokasi & simpan", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

/**
 * Bottom sheet for `Impor data...`.
 *
 * The preview, counts, conflict decision and summary all come from Rust; this
 * sheet renders them and forwards the cashier's choices.
 */
@Composable
fun ImportDataSheet(
    state: ImportUiState,
    onPickFile: () -> Unit,
    onPolicyChange: (TransferConflictPolicy) -> Unit,
    onConfirmTextChange: (String) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    colors: OrderColors,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .heightIn(max = 620.dp)
            .verticalScroll(rememberScrollState())
            .testTag("import-sheet"),
    ) {
        SheetTitle(title = "Impor data", colors = colors)
        Text(
            text = "Menambahkan atau memperbarui data warung dari file cadangan " +
                "aplikasi ini.",
            color = colors.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        when (val current = state) {
            ImportUiState.Idle -> {
                Button(
                    onClick = onPickFile,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("import-pick-file"),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) { Text("Pilih file", fontWeight = FontWeight.SemiBold) }
            }
            ImportUiState.Picking -> Hint(text = "Menunggu file dipilih...", colors = colors)
            ImportUiState.Validating -> {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().testTag("import-validating"),
                    color = colors.accent,
                    trackColor = colors.divider,
                )
                Hint(text = "Memeriksa file, belum ada yang ditulis...", colors = colors)
            }
            is ImportUiState.Preview -> ImportPreviewContent(
                state = current,
                onPolicyChange = onPolicyChange,
                onConfirmTextChange = onConfirmTextChange,
                onStart = onStart,
                onCancel = onCancel,
                colors = colors,
            )
            is ImportUiState.Importing -> {
                val feedback = transferFeedback(
                    elapsedMillis = rememberTransferElapsed(running = true),
                    fraction = current.fraction,
                )
                if (feedback.showIndicator) {
                    if (feedback.fraction != null) {
                        LinearProgressIndicator(
                            progress = { feedback.fraction },
                            modifier = Modifier.fillMaxWidth().testTag("import-progress"),
                            color = colors.accent,
                            trackColor = colors.divider,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().testTag("import-progress"),
                            color = colors.accent,
                            trackColor = colors.divider,
                        )
                    }
                    Text(
                        text = "Menulis data... ${importProgressText(current)} " +
                            "(${formatCount(current.insert)} baru, " +
                            "${formatCount(current.replace)} diperbarui)",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 8.dp).testTag("import-progress-text"),
                    )
                }
                if (feedback.showCancel) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.padding(top = 4.dp).testTag("import-cancel"),
                    ) { Text("Batalkan", color = colors.textSecondary) }
                }
            }
            is ImportUiState.Done -> {
                ResultBox(
                    title = "Import selesai ✓",
                    detail = summaryText(current.summary),
                    colors = colors,
                    tag = "import-done",
                )
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .heightIn(min = 48.dp)
                        .testTag("import-done-close"),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) { Text("Lihat laporan", fontWeight = FontWeight.SemiBold) }
            }
            is ImportUiState.Cancelled -> {
                ResultBox(
                    title = "Dibatalkan (sebagian sudah tersimpan)",
                    detail = summaryText(current.summary),
                    colors = colors,
                    tag = "import-cancelled",
                )
            }
            is ImportUiState.Failed -> {
                ResultBox(
                    title = "Import gagal",
                    detail = current.message +
                        (current.partial?.let { " · ${summaryText(it)}" } ?: ""),
                    colors = colors,
                    tag = "import-failed",
                )
            }
        }
        if (state !is ImportUiState.Done) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.padding(top = 8.dp).testTag("import-close"),
            ) { Text("Tutup", color = colors.textSecondary) }
        }
    }
}

@Composable
private fun ImportPreviewContent(
    state: ImportUiState.Preview,
    onPolicyChange: (TransferConflictPolicy) -> Unit,
    onConfirmTextChange: (String) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    colors: OrderColors,
) {
    val preview = state.preview
    if (state.policyBusy) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().testTag("import-policy-busy"),
            color = colors.accent,
            trackColor = colors.divider,
        )
    }
    Text(
        text = state.fileName,
        color = colors.textPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("import-file-name"),
    )
    Text(
        text = "${formatCount(preview.counts.insert)} baru · " +
            "${formatCount(preview.counts.update)} diperbarui · " +
            "${formatCount(preview.counts.skip)} dilewati · " +
            "${formatCount(preview.counts.error)} error",
        color = colors.textPrimary,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 6.dp).testTag("import-counts"),
    )
    Text(
        text = "${formatCount(preview.orders)} pesanan " +
            "(${formatCount(preview.items)} item) · " +
            "${formatCount(preview.purchases)} pembelian " +
            "(${formatCount(preview.purchaseItems)} item) · " +
            "${formatCount(preview.catalog)} produk · " +
            "${formatCount(preview.paymentMethods)} metode bayar" +
            if (preview.hasStore) " · setelan toko" else "",
        color = colors.textSecondary,
        fontSize = 12.sp,
        modifier = Modifier.testTag("import-groups"),
    )
    Text(
        text = "Dari ${preview.appVersion.ifBlank { "aplikasi ini" }} · " +
            "dibuat ${preview.exportedAt}",
        color = colors.textSecondary,
        fontSize = 11.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
    if (preview.errors.isNotEmpty()) {
        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 8.dp))
        ErrorList(errors = preview.errors, truncated = preview.errorsTruncated, colors = colors)
    }

    SectionLabel(text = "Kebijakan konflik", colors = colors)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PolicyRow(
            label = "Lewati yang sudah ada",
            tag = "import-policy-skip",
            selected = state.policy == TransferConflictPolicy.SkipExisting,
            enabled = !state.policyBusy,
            colors = colors,
            onClick = { onPolicyChange(TransferConflictPolicy.SkipExisting) },
        )
        PolicyRow(
            label = "Perbarui bila file lebih baru",
            tag = "import-policy-newer",
            selected = state.policy == TransferConflictPolicy.UpdateIfNewer,
            enabled = !state.policyBusy,
            colors = colors,
            onClick = { onPolicyChange(TransferConflictPolicy.UpdateIfNewer) },
        )
        PolicyRow(
            label = "Timpa dengan isi file",
            tag = "import-policy-replace",
            selected = state.policy == TransferConflictPolicy.ReplaceAll,
            enabled = !state.policyBusy,
            colors = colors,
            onClick = { onPolicyChange(TransferConflictPolicy.ReplaceAll) },
        )
    }
    if (state.policy == TransferConflictPolicy.ReplaceAll) {
        Hint(
            text = "Baris yang ada di file menimpa punya HP ini tanpa melihat tanggal, " +
                "termasuk yang lebih baru; data lain di HP ini tetap. Ketik " +
                "$REPLACE_ALL_CONFIRMATION untuk mengizinkan, dan seluruh import berjalan " +
                "dalam satu transaksi.",
            colors = colors,
        )
        TextField(
            value = state.confirmText,
            onValueChange = onConfirmTextChange,
            placeholder = { Text(REPLACE_ALL_CONFIRMATION, color = colors.textSecondary) },
            singleLine = true,
            colors = sheetFieldColors(colors),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                .testTag("import-confirm-text"),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        TextButton(onClick = onCancel, modifier = Modifier.testTag("import-preview-cancel")) {
            Text("Batal")
        }
        Button(
            onClick = onStart,
            enabled = state.canImport(),
            modifier = Modifier.heightIn(min = 48.dp).testTag("import-start"),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent,
            ),
        ) { Text("Mulai import", fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun ErrorList(
    errors: List<TransferLineError>,
    truncated: Boolean,
    colors: OrderColors,
) {
    Text(
        text = "Error per baris",
        color = colors.textPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
    )
    errors.take(MAX_SHOWN_ERRORS).forEach { error ->
        Text(
            text = "baris ${formatCount(error.line)}: ${error.reason}",
            color = colors.textSecondary,
            fontSize = 12.sp,
        )
    }
    if (truncated || errors.size > MAX_SHOWN_ERRORS) {
        Text(
            text = "Masih ada error lain yang tidak ditampilkan.",
            color = colors.textSecondary,
            fontSize = 12.sp,
        )
    }
    Text(
        text = "Baris yang salah tidak ditulis; perbaiki file lalu impor ulang.",
        color = colors.textSecondary,
        fontSize = 11.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun PolicyRow(
    label: String,
    tag: String,
    selected: Boolean,
    enabled: Boolean,
    colors: OrderColors,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) colors.surfaceElevated else colors.card,
                RoundedCornerShape(10.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(
                selectedColor = colors.accent,
                unselectedColor = colors.textSecondary,
                disabledSelectedColor = colors.disabledContent,
                disabledUnselectedColor = colors.disabledContent,
            ),
            modifier = Modifier.testTag("$tag-check"),
        )
        Text(
            text = label,
            color = if (enabled) colors.textPrimary else colors.textSecondary,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun ScopeCheck(
    label: String,
    checked: Boolean,
    tag: String,
    colors: OrderColors,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(
                checkedColor = colors.accent,
                uncheckedColor = colors.textSecondary,
                checkmarkColor = colors.onAccent,
            ),
            modifier = Modifier.testTag(tag),
        )
        Text(text = label, color = colors.textPrimary, fontSize = 13.sp)
    }
}

@Composable
private fun FormatChip(
    label: String,
    selected: Boolean,
    tag: String,
    colors: OrderColors,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = Modifier.testTag(tag),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = colors.accent,
            selectedLabelColor = colors.onAccent,
            containerColor = colors.card,
            labelColor = colors.textPrimary,
        ),
    )
}

@Composable
private fun SheetTitle(title: String, colors: OrderColors) {
    Text(
        text = title,
        color = colors.textPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

@Composable
private fun SectionLabel(text: String, colors: OrderColors) {
    Text(
        text = text,
        color = colors.textSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

@Composable
private fun Hint(text: String, colors: OrderColors) {
    Text(
        text = text,
        color = colors.textSecondary,
        fontSize = 11.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun ResultBox(
    title: String,
    detail: String,
    colors: OrderColors,
    tag: String,
) {
    val (icon, tint) = when {
        tag == "import-done" || tag == "export-saved" -> Icons.Filled.CheckCircle to colors.accent
        tag.contains("failed") -> Icons.Filled.ErrorOutline to Color(0xFFE5484D)
        tag.contains("cancelled") -> Icons.Filled.Info to Color(0xFFF5A524)
        else -> Icons.Filled.Info to colors.textSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card)
            .border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.padding(end = 10.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(text = detail, color = colors.textSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun sheetFieldColors(colors: OrderColors) = TextFieldDefaults.colors(
    focusedContainerColor = colors.inputBox,
    unfocusedContainerColor = colors.inputBox,
    focusedTextColor = colors.textPrimary,
    unfocusedTextColor = colors.textPrimary,
    cursorColor = colors.accent,
    focusedIndicatorColor = colors.accent,
    unfocusedIndicatorColor = colors.divider,
)

/** At most this many rejected lines are listed; the rest is a count. */
const val MAX_SHOWN_ERRORS: Int = 100

/**
 * A running import/export shows an indicator only after this delay.
 *
 * Shorter waits would make short writes flash an indicator; longer ones make
 * the button look dead (0.5 s is the usual upper bound for "instant").
 */
const val TRANSFER_INDICATOR_DELAY_MS: Long = 500

/** After this long a running transfer must show a progress bar. */
const val TRANSFER_DETAILED_PROGRESS_MS: Long = 3_000

/** After this long the Cancel button is mandatory. */
const val TRANSFER_CANCEL_REQUIRED_MS: Long = 10_000

/** What one running transfer shows right now. */
data class TransferFeedback(
    /** Nothing yet: the operation may still finish quickly. */
    val showIndicator: Boolean,
    /** Show a progress bar (determinate when [fraction] is not null). */
    val showDetailedProgress: Boolean,
    /** Show the Cancel button. */
    val showCancel: Boolean,
    /** Written rows over planned rows, when the total is known. */
    val fraction: Float?,
)

/**
 * Decide the indicator from the elapsed time, per [TRANSFER_INDICATOR_DELAY_MS],
 * [TRANSFER_DETAILED_PROGRESS_MS] and [TRANSFER_CANCEL_REQUIRED_MS].
 *
 * A determinate [fraction] (import) upgrades the indicator to detailed progress
 * as soon as it is known; an export without a count keeps the spinner until
 * 3 s.
 */
fun transferFeedback(
    elapsedMillis: Long,
    fraction: Float? = null,
    cancelAvailable: Boolean = true,
): TransferFeedback {
    val showIndicator = elapsedMillis >= TRANSFER_INDICATOR_DELAY_MS
    val detailed = showIndicator &&
        (elapsedMillis >= TRANSFER_DETAILED_PROGRESS_MS || fraction != null)
    return TransferFeedback(
        showIndicator = showIndicator,
        showDetailedProgress = detailed,
        showCancel = cancelAvailable && (detailed || elapsedMillis >= TRANSFER_CANCEL_REQUIRED_MS),
        fraction = fraction,
    )
}

/** `120 dari 480 baris`, or just the written count when the total is unknown. */
fun importProgressText(state: ImportUiState.Importing): String =
    if (state.planned > 0) {
        "${formatCount(state.written)} dari ${formatCount(state.planned)} baris"
    } else {
        "${formatCount(state.written)} baris"
    }

/**
 * Elapsed time of one running transfer.
 *
 * Keyed by `running` as a boolean so progress updates do not restart the
 * clock, while the next run (after a result state in between) does.
 */
@Composable
fun rememberTransferElapsed(running: Boolean): Long {
    var elapsed by remember(running) { mutableStateOf(0L) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val start = Clock.System.now().toEpochMilliseconds()
        while (true) {
            elapsed = Clock.System.now().toEpochMilliseconds() - start
            delay(ELAPSED_TICK_MS)
        }
    }
    return elapsed
}

/** How often the elapsed clock updates while a transfer runs. */
const val ELAPSED_TICK_MS: Long = 250

/** One line tally for the result boxes. */
fun summaryText(summary: TransferSummary): String =
    "${formatCount(summary.insert)} baru · ${formatCount(summary.update)} diperbarui · " +
        "${formatCount(summary.skip)} dilewati · ${formatCount(summary.error)} error"
