package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.canConnect
import id.warung.monitor.feature.order.domain.fraction
import id.warung.monitor.feature.order.domain.LanReceiveState

/** Which tab of "Pindahkan data" is open. */
enum class LanTab { Kirim, Terima }

/**
 * "Pindahkan data" screen: send a backup to another phone on the same Wi-Fi,
 * or receive one.
 *
 * Stateless on purpose: every piece of state arrives as a value and every tap
 * leaves through a callback, so the Compose tests can drive each state without
 * a server or a camera. The real controllers live in the app shell.
 */
@Composable
fun LanTransferScreen(
    tab: LanTab,
    send: LanSendState,
    receive: LanReceiveState,
    receiveAddress: String?,
    receiveNotice: String? = null,
    receivePolicy: TransferConflictPolicy,
    importing: Boolean,
    policyBusy: Boolean = false,
    onlyCurrentPeriod: Boolean,
    darkTheme: Boolean,
    onTabChange: (LanTab) -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onSelectPeer: (LanDiscovery.Peer) -> Unit,
    onManualAddress: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onConnect: () -> Unit,
    onOnlyCurrentPeriodChange: (Boolean) -> Unit,
    onCancelSend: () -> Unit,
    onReceiveNewCode: () -> Unit,
    onPolicyChange: (TransferConflictPolicy) -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var manual by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 6.dp, start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("lan-back")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = "Pindahkan data",
                color = colors.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        PrimaryTabRow(
            selectedTabIndex = tab.ordinal,
            containerColor = colors.background,
            contentColor = colors.accent,
            divider = {},
        ) {
            Tab(
                selected = tab == LanTab.Kirim,
                onClick = { onTabChange(LanTab.Kirim) },
                modifier = Modifier.testTag("lan-send-tab"),
                text = { Text("Kirim") },
            )
            Tab(
                selected = tab == LanTab.Terima,
                onClick = { onTabChange(LanTab.Terima) },
                modifier = Modifier.testTag("lan-receive-tab"),
                text = { Text("Terima") },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                LanTab.Kirim -> SendTab(
                    state = send,
                    manual = manual,
                    onManualChange = { manual = it },
                    onlyCurrentPeriod = onlyCurrentPeriod,
                    onOnlyCurrentPeriodChange = onOnlyCurrentPeriodChange,
                    colors = colors,
                    onSearch = onSearch,
                    onSelectPeer = onSelectPeer,
                    onManualConnect = { onManualAddress(manual) },
                    onCodeChange = onCodeChange,
                    onConnect = onConnect,
                    onCancel = onCancelSend,
                )
                LanTab.Terima -> ReceiveTab(
                    state = receive,
                    address = receiveAddress,
                    notice = receiveNotice,
                    policy = receivePolicy,
                    importing = importing,
                    policyBusy = policyBusy,
                    colors = colors,
                    onNewCode = onReceiveNewCode,
                    onPolicyChange = onPolicyChange,
                    onImport = onImport,
                )
            }
        }
    }
}

@Composable
private fun SendTab(
    state: LanSendState,
    manual: String,
    onManualChange: (String) -> Unit,
    onlyCurrentPeriod: Boolean,
    onOnlyCurrentPeriodChange: (Boolean) -> Unit,
    colors: OrderColors,
    onSearch: () -> Unit,
    onSelectPeer: (LanDiscovery.Peer) -> Unit,
    onManualConnect: () -> Unit,
    onCodeChange: (String) -> Unit,
    onConnect: () -> Unit,
    onCancel: () -> Unit,
) {
    when (state) {
        is LanSendState.Idle -> {
            PrimaryButton(
                text = if (state.searching) "Mencari HP penerima..." else "Cari HP penerima",
                enabled = !state.searching,
                colors = colors,
                tag = "lan-search",
                onClick = onSearch,
            )
            if (state.searching) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
                }
            }
            state.error?.let { ErrorText(it, colors) }
            state.peers.forEach { peer ->
                PeerRow(peer = peer, colors = colors, onClick = { onSelectPeer(peer) })
            }
            SectionTitle("Atau isi alamat manual", colors)
            Hint(
                "Dipakai bila HP penerima tidak muncul. Lihat alamat:port di layar Terima.",
                colors,
            )
            TextField(
                value = manual,
                onValueChange = onManualChange,
                singleLine = true,
                placeholder = { Text("192.168.43.1:8080") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                colors = fieldColors(colors),
                modifier = Modifier.fillMaxWidth().testTag("lan-manual-address"),
            )
            PrimaryButton(
                text = "Hubungkan manual",
                enabled = manual.isNotBlank(),
                colors = colors,
                tag = "lan-manual-connect",
                onClick = onManualConnect,
            )
            PeriodChoice(onlyCurrentPeriod, onOnlyCurrentPeriodChange, colors)
        }
        is LanSendState.Paired -> {
            SectionTitle("Kirim ke", colors)
            PeerRow(peer = state.peer, colors = colors, onClick = {})
            Hint("Ketik kode 6 digit yang tampil di HP penerima.", colors)
            TextField(
                value = state.typedCode,
                onValueChange = onCodeChange,
                singleLine = true,
                placeholder = { Text("123456") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                colors = fieldColors(colors),
                modifier = Modifier.fillMaxWidth().testTag("lan-code"),
            )
            state.error?.let { ErrorText(it, colors) }
            PrimaryButton(
                text = if (state.connecting) "Menghubungkan..." else "Hubungkan",
                enabled = state.canConnect,
                colors = colors,
                tag = "lan-send-button",
                onClick = onConnect,
            )
            PeriodChoice(onlyCurrentPeriod, onOnlyCurrentPeriodChange, colors)
            Hint(
                "Berkas berisi data pesanan, katalog, dan pengaturan toko. " +
                    "Hanya dikirim saat tombol ditekan.",
                colors,
            )
        }
        is LanSendState.Exporting -> Busy("Menyiapkan berkas...", colors, onCancel)
        is LanSendState.Uploading -> {
            Busy("Mengirim ${state.fileName}", colors, onCancel)
            LinearProgressIndicator(
                progress = { state.fraction() },
                color = colors.accent,
                trackColor = colors.divider,
                modifier = Modifier.fillMaxWidth().testTag("lan-progress"),
            )
            Hint(
                "${formatBytes(state.sent)} dari ${formatBytes(state.total)} " +
                    "(${(state.fraction() * 100).toInt()}%)",
                colors,
            )
            Hint("Jangan tutup layar ini sampai selesai.", colors)
        }
        is LanSendState.Done -> {
            SuccessTitle("Terkirim", colors)
            Hint(
                "HP penerima sudah menerima ${formatCount(state.lines)} baris " +
                    "(${formatBytes(state.bytes)}).",
                colors,
            )
            Hint(
                "Pratinjau di sana: ${formatCount(state.insert)} baru, " +
                    "${formatCount(state.update)} diubah, ${formatCount(state.skip)} dilewati, " +
                    "${formatCount(state.errorRows)} ditolak.",
                colors,
            )
            Hint("Tekan Impor di HP penerima untuk menyimpan datanya.", colors)
            SecondaryButton("Kirim lagi", colors, "lan-send-again", onCancel)
        }
        is LanSendState.Failed -> {
            ErrorText(state.message, colors)
            PrimaryButton("Coba lagi", state.retryable, colors, "lan-send-retry", onCancel)
        }
    }
}

@Composable
private fun ReceiveTab(
    state: LanReceiveState,
    address: String?,
    notice: String?,
    policy: TransferConflictPolicy,
    importing: Boolean,
    policyBusy: Boolean,
    colors: OrderColors,
    onNewCode: () -> Unit,
    onPolicyChange: (TransferConflictPolicy) -> Unit,
    onImport: () -> Unit,
) {
    when (state) {
        is LanReceiveState.Waiting -> {
            SectionTitle("Kode untuk HP pengirim", colors)
            Text(
                text = state.code,
                color = colors.accent,
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 8.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag("lan-receive-code"),
            )
            Hint("Berlaku 2 menit. Tiga kode salah menutup sesi ini.", colors)
            SectionTitle("Alamat manual", colors)
            Hint(
                address ?: "Alamat Wi-Fi belum terbaca. Pastikan Wi-Fi menyala dan satu jaringan.",
                colors,
            )
            notice?.let { Hint(it, colors) }
            SecondaryButton("Kode baru", colors, "lan-new-code", onNewCode)
        }
        LanReceiveState.Uploading -> Busy("Menerima berkas dari HP pengirim...", colors)
        is LanReceiveState.Ready -> {
            SectionTitle("Pratinjau dari ${state.source.ifBlank { "HP pengirim" }}", colors)
            PreviewCounts(state.preview, colors)
            // None of these choices writes anything: each one only re-runs
            // the Rust preview. Disabling them while an import runs keeps
            // the casher from changing the policy behind the running batch.
            PolicyChooser(policy, colors, enabled = !importing, onChange = onPolicyChange)
            // The preview belongs to the policy that produced it; until the
            // re-preview for a newly chosen policy lands, importing would
            // write with rules the cashier has not seen.
            val waitingPreview = policyBusy || state.policy != policy
            PrimaryButton(
                text = when {
                    importing -> "Mengimpor..."
                    waitingPreview -> "Menyiapkan pratinjau..."
                    else -> "Impor sekarang"
                },
                enabled = !importing && !waitingPreview && canImport(state.preview),
                colors = colors,
                tag = "lan-import-button",
                onClick = onImport,
            )
            if (state.preview.counts.error > 0) {
                ErrorText(
                    "Ada ${formatCount(state.preview.counts.error)} baris yang tidak valid. " +
                        "Minta pengirim memperbaiki berkasnya.",
                    colors,
                )
            }
            state.importError?.let { message ->
                ErrorText(message, colors)
                Hint(
                    "Berkas masih tersimpan di HP ini. Tekan Impor lagi untuk melanjutkan; " +
                        "data yang sudah masuk tidak digandakan.",
                    colors,
                )
            }
        }
        is LanReceiveState.Done -> {
            SuccessTitle("Impor selesai", colors)
            Hint(
                "${formatCount(state.insert)} baru, ${formatCount(state.update)} diubah, " +
                    "${formatCount(state.skip)} dilewati, ${formatCount(state.error)} ditolak.",
                colors,
            )
            SecondaryButton("Terima lagi", colors, "lan-receive-again", onNewCode)
        }
        is LanReceiveState.Failed -> {
            ErrorText(state.message, colors)
            Hint(
                "Minta HP pengirim mengirim ulang; bila masih gagal, buat kode baru.",
                colors,
            )
            SecondaryButton("Kode baru", colors, "lan-new-code", onNewCode)
        }
        LanReceiveState.Closed -> {
            ErrorText("Sesi terlalu banyak percobaan atau sudah ditutup.", colors)
            SecondaryButton("Mulai sesi baru", colors, "lan-receive-again", onNewCode)
        }
    }
}

/** The same gate as the file import: something must change and nothing may be invalid. */
internal fun canImport(preview: TransferPreview): Boolean =
    preview.counts.error == 0 && (preview.counts.insert + preview.counts.update) > 0

@Composable
private fun PreviewCounts(preview: TransferPreview, colors: OrderColors) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .padding(12.dp)
            .testTag("lan-preview-counts"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CountRow("Data baru", preview.counts.insert, colors)
        CountRow("Diubah", preview.counts.update, colors)
        CountRow("Dilewati", preview.counts.skip, colors)
        CountRow("Ditolak", preview.counts.error, colors)
        HorizontalDivider(color = colors.divider, modifier = Modifier.padding(vertical = 4.dp))
        CountRow("Pesanan", preview.orders, colors)
        CountRow("Item pesanan", preview.items, colors)
        CountRow("Produk katalog", preview.catalog, colors)
        CountRow("Pembelian", preview.purchases, colors)
        Hint(
            "Dibuat versi ${preview.appVersion.ifBlank { "?" }} pada " +
                preview.exportedAt.ifBlank { "?" },
            colors,
        )
    }
}

@Composable
private fun CountRow(label: String, value: Int, colors: OrderColors) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = colors.textSecondary, fontSize = 13.sp)
        Text(
            formatCount(value),
            color = colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun PolicyChooser(
    policy: TransferConflictPolicy,
    colors: OrderColors,
    enabled: Boolean,
    onChange: (TransferConflictPolicy) -> Unit,
) {
    SectionTitle("Bila data sudah ada", colors)
    val choices = listOf(
        TransferConflictPolicy.UpdateIfNewer to "Pakai yang lebih baru (disarankan)",
        TransferConflictPolicy.SkipExisting to "Pertahankan data di HP ini",
        TransferConflictPolicy.ReplaceAll to "Timpa baris yang ada dengan kiriman",
    )
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.card),
    ) {
        choices.forEach { (value, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) { onChange(value) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = policy == value,
                    onClick = { onChange(value) },
                    enabled = enabled,
                    colors = RadioButtonDefaults.colors(selectedColor = colors.accent),
                )
                Text(label, color = colors.textPrimary, fontSize = 13.sp)
            }
        }
    }
    if (policy == TransferConflictPolicy.ReplaceAll) {
        // The import never deletes a row missing from the file: it only
        // replaces the rows the file carries, ignoring its timestamps.
        ErrorText(
            "Baris yang ada di kiriman akan menimpa punya HP ini, termasuk yang lebih baru. " +
                "Data lain di HP ini tetap.",
            colors,
        )
    }
}

@Composable
private fun PeerRow(peer: LanDiscovery.Peer, colors: OrderColors, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Wifi, contentDescription = null, tint = colors.accent)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                peer.name,
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text("${peer.host}:${peer.port}", color = colors.textSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun PeriodChoice(
    onlyCurrentPeriod: Boolean,
    onChange: (Boolean) -> Unit,
    colors: OrderColors,
) {
    SectionTitle("Data yang dikirim", colors)
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.card),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(false) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = !onlyCurrentPeriod,
                onClick = { onChange(false) },
                colors = RadioButtonDefaults.colors(selectedColor = colors.accent),
            )
            Text("Semua data (backup penuh)", color = colors.textPrimary, fontSize = 13.sp)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(true) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = onlyCurrentPeriod,
                onClick = { onChange(true) },
                colors = RadioButtonDefaults.colors(selectedColor = colors.accent),
            )
            Text("Hanya periode yang sedang tampil", color = colors.textPrimary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Busy(text: String, colors: OrderColors, onCancel: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
        Text(text, color = colors.textPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
    if (onCancel != null) {
        SecondaryButton("Batal", colors, "lan-cancel", onCancel)
    }
}

@Composable
private fun SectionTitle(text: String, colors: OrderColors) {
    Text(
        text = text,
        color = colors.textSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp),
    )
}

@Composable
private fun Hint(text: String, colors: OrderColors) {
    Text(
        text = text,
        color = colors.textSecondary,
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 4.dp),
    )
}

@Composable
private fun ErrorText(text: String, colors: OrderColors) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = deleteRed(colors))
        Text(text, color = deleteRed(colors), fontSize = 13.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SuccessTitle(text: String, colors: OrderColors) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = colors.accent)
        Text(text, color = colors.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PrimaryButton(
    text: String,
    enabled: Boolean,
    colors: OrderColors,
    tag: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            disabledContainerColor = colors.disabledContainer,
            disabledContentColor = colors.disabledContent,
        ),
    ) {
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SecondaryButton(text: String, colors: OrderColors, tag: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Text(text, color = colors.accent)
    }
}

@Composable
private fun fieldColors(colors: OrderColors) = TextFieldDefaults.colors(
    focusedContainerColor = colors.card,
    unfocusedContainerColor = colors.card,
    focusedIndicatorColor = colors.accent,
    unfocusedIndicatorColor = colors.divider,
    focusedTextColor = colors.textPrimary,
    unfocusedTextColor = colors.textPrimary,
    cursorColor = colors.accent,
)

/** Readable red on a dark card; the deep red on a light one. */
private fun deleteRed(colors: OrderColors): Color =
    if (colors.background.luminance() < 0.5f) Color(0xFFFF6B6B) else Color(0xFFD32F2F)

private fun Color.luminance(): Float =
    (0.2126 * red + 0.7152 * green + 0.0722 * blue).toFloat()
