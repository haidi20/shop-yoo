package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting

/** Destructive action color, readable on both themes with white text. */
private val DeleteRed = Color(0xFFD32F2F)

/**
 * Store identity used on the receipt header.
 *
 * The two switches only hide a row on the receipt; the typed value stays so it
 * can be shown again. [onSave] persists the whole row at once and [onDelete]
 * removes it so the app falls back to the default store identity.
 */
@Composable
fun StoreSettingsScreen(
    settings: StoreSettings,
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onSave: (StoreSettings) -> Unit,
    onDelete: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable(settings.name) { mutableStateOf(settings.name) }
    var phone by rememberSaveable(settings.phone) { mutableStateOf(settings.phone) }
    var tiktok by rememberSaveable(settings.tiktok) { mutableStateOf(settings.tiktok) }
    var showPhone by rememberSaveable(settings.showPhone) { mutableStateOf(settings.showPhone) }
    var showTiktok by rememberSaveable(settings.showTiktok) {
        mutableStateOf(settings.showTiktok)
    }
    var timeZone by rememberSaveable { mutableStateOf(settings.timeZone) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
            .testTag("store-settings-screen"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Pengaturan toko",
                color = colors.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onToggleTheme,
                modifier = Modifier.testTag("settings-theme-toggle"),
            ) {
                Icon(
                    imageVector = if (darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                    contentDescription = if (darkTheme) "Mode terang" else "Mode gelap",
                    tint = colors.textPrimary,
                )
            }
        }
        SettingsField(
            colors = colors,
            label = "Nama toko",
            value = name,
            placeholder = "Cemilin Pempek Samarinda",
            onValueChange = { name = it },
            tag = "settings-name",
        )
        SettingsField(
            colors = colors,
            label = "No HP toko",
            value = phone,
            placeholder = "0812...",
            onValueChange = { phone = it.filter { c -> c.isDigit() || c == '+' || c == '-' } },
            keyboardType = KeyboardType.Phone,
            tag = "settings-phone",
        )
        SettingsField(
            colors = colors,
            label = "Username TikTok",
            value = tiktok,
            placeholder = "@cemilinpempek",
            onValueChange = { tiktok = it },
            tag = "settings-tiktok",
        )
        ToggleRow(
            colors = colors,
            title = "Tampilkan No HP toko",
            subtitle = if (showPhone && phone.isNotBlank()) {
                "Struk menampilkan ${phone.trim()}"
            } else {
                "Baris No HP disembunyikan dari struk"
            },
            checked = showPhone,
            onCheckedChange = { showPhone = it },
            tag = "settings-show-phone",
        )
        ToggleRow(
            colors = colors,
            title = "Tampilkan TikTok",
            subtitle = if (showTiktok && tiktok.isNotBlank()) {
                "Struk menampilkan ${StoreSettings(tiktok = tiktok).tiktokHandle}"
            } else {
                "Baris TikTok disembunyikan dari struk"
            },
            checked = showTiktok,
            onCheckedChange = { showTiktok = it },
            tag = "settings-show-tiktok",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Zona waktu tampilan",
                color = colors.textPrimary,
                fontSize = 15.sp,
            )
            Text(
                text = "Data tersimpan dalam UTC; tanggal dan jam ditampilkan " +
                    "menurut zona ini.",
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
            TimeZoneSetting.entries.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { timeZone = option }
                        .testTag("settings-timezone-${option.name.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = timeZone == option,
                        onClick = { timeZone = option },
                        colors = RadioButtonDefaults.colors(selectedColor = colors.accent),
                    )
                    Text(
                        text = option.label,
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                    )
                }
            }
            Text(
                text = "Contoh: ${timeZone.format(System.currentTimeMillis())}",
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Pratinjau judul struk",
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
            Text(
                text = StoreSettings(name = name).receiptTitle,
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (showTiktok && tiktok.isNotBlank()) {
                Text(
                    text = "TikTok : ${StoreSettings(tiktok = tiktok).tiktokHandle}",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
            if (showPhone && phone.isNotBlank()) {
                Text(
                    text = "No HP Toko : ${phone.trim()}",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
        }
        Button(
            onClick = {
                onSave(
                    StoreSettings(
                        name = name,
                        phone = phone,
                        tiktok = tiktok,
                        showPhone = showPhone,
                        showTiktok = showTiktok,
                        timeZone = timeZone,
                    ),
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("settings-save"),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
            ),
        ) {
            Text(
                text = "Simpan pengaturan",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
            )
        }
        Text(
            text = "Pengaturan disimpan di perangkat ini dan dipakai sebagai header struk.",
            color = colors.textSecondary,
            fontSize = 12.sp,
        )
        Button(
            onClick = { confirmingDelete = true },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("settings-delete"),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = DeleteRed,
                contentColor = Color.White,
            ),
        ) {
            Text(
                text = "Hapus pengaturan toko",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
            )
        }
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Hapus pengaturan toko?") },
            text = {
                Text(
                    "Nama toko, no HP, TikTok, zona waktu, dan pilihan tampil akan " +
                        "dihapus. Pengaturan kembali ke default dan tidak bisa dibatalkan.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingDelete = false
                        onDelete()
                    },
                    modifier = Modifier.testTag("settings-delete-confirm"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DeleteRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmingDelete = false },
                    modifier = Modifier.testTag("settings-delete-cancel"),
                ) {
                    Text("Batal", color = colors.textPrimary)
                }
            },
        )
    }
}

@Composable
private fun SettingsField(
    colors: OrderColors,
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    tag: String,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = label, color = colors.textSecondary, fontSize = 13.sp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            cursorBrush = SolidColor(colors.accent),
            textStyle = TextStyle(color = colors.textPrimary, fontSize = 16.sp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.inputBox)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag(tag),
            decorationBox = { innerTextField ->
                if (value.isEmpty()) {
                    Text(text = placeholder, color = colors.textSecondary, fontSize = 16.sp)
                }
                innerTextField()
            },
        )
    }
}

@Composable
private fun ToggleRow(
    colors: OrderColors,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = colors.textPrimary, fontSize = 15.sp)
            Text(text = subtitle, color = colors.textSecondary, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
            ),
            modifier = Modifier.testTag(tag),
        )
    }
}
