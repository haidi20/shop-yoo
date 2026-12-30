package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.data.LogoImage
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting

/** Destructive action color, readable on both themes with white text. */
private val DeleteRed = Color(0xFFD32F2F)

/**
 * Red used for destructive *text* on a card. 0xD32F2F works as a filled
 * button but only reaches 3.6:1 as body text on the dark card, so the dark
 * theme lifts it to 0xFF6B6B (6.5:1). Light keeps the deeper red (5.0:1).
 */
private fun deleteTextColor(colors: OrderColors): Color =
    if (!colors.onAccent.matchesLight()) Color(0xFFFF6B6B) else DeleteRed

/** The dark palette uses near-black text on the accent; light uses white. */
private fun Color.matchesLight(): Boolean = (0.2126 * red + 0.7152 * green + 0.0722 * blue) > 0.5

/**
 * Store identity used on the receipt header.
 *
 * The two switches only hide a row on the receipt; the typed value stays so it
 * can be shown again. There is no save button: every edit is reported through
 * [onChange], and the caller debounces it into the local database. [onDelete]
 * removes the row so the app falls back to the default store identity. The
 * logo row only summarizes the stored logo; picking, replacing, hiding or
 * deleting it happens on [StoreLogoScreen], opened through [onOpenLogo].
 * [onOpenCatalog] and [onOpenPaymentMethods] open the CRUD pages of the
 * products and payment methods the order form offers. [onOpenBackup] opens
 * the Google Drive sync and backup screen owned by the app shell.
 */
@Composable
fun StoreSettingsScreen(
    settings: StoreSettings,
    appVersion: String = "",
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onChange: (StoreSettings) -> Unit,
    onTextChange: ((String, StoreSettings, String) -> Unit)? = null,
    shownText: (String, String) -> String = { _, saved -> saved },
    onOpenLogo: () -> Unit = {},
    onOpenCatalog: () -> Unit = {},
    onOpenPaymentMethods: () -> Unit = {},
    onOpenPurchases: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenLanTransfer: () -> Unit = {},
    onLeave: () -> Unit = {},
    onDelete: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    // Collapsed by default: the header already shows the active zone, and the
    // four radio rows only appear when the cashier taps it.
    var timeZoneExpanded by rememberSaveable { mutableStateOf(false) }

    // Leaving the screen flushes the last edit that may still be inside the
    // caller's debounce window.
    DisposableEffect(Unit) {
        onDispose { onLeave() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            // The round `+` of the bottom bar sticks up over the content, so
            // the last row (delete) must be scrollable clear of it.
            .padding(start = 16.dp, end = 16.dp, bottom = 32.dp)
            .testTag("store-settings-screen"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp),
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

        // Identity: what the customer reads on the receipt header.
        SettingsSection(title = "Identitas toko", colors = colors) {
            StoreIdentityCard(
                colors = colors,
                settings = settings,
                shownText = shownText,
                onChange = onChange,
                onTextChange = onTextChange,
                onOpenLogo = onOpenLogo,
            )
        }

        // Catalogue + payment methods: the data the order form offers.
        SettingsSection(title = "Data pesanan", colors = colors) {
            SettingsGroup(colors = colors) {
                SettingsLinkRow(
                    colors = colors,
                    icon = Icons.Filled.Inventory2,
                    iconTint = colors.accent,
                    title = "Katalog produk",
                    subtitle = "Tambah, ubah, atau hapus produk pesanan",
                    tag = "settings-catalog-row",
                    onClick = onOpenCatalog,
                )
                SettingsDivider(colors = colors)
                SettingsLinkRow(
                    colors = colors,
                    icon = Icons.Filled.Payments,
                    iconTint = colors.accent,
                    title = "Metode pembayaran",
                    subtitle = "Tambah, ubah, atau hapus metode pembayaran",
                    tag = "settings-payment-row",
                    onClick = onOpenPaymentMethods,
                )
                SettingsDivider(colors = colors)
                SettingsLinkRow(
                    colors = colors,
                    icon = Icons.Filled.ShoppingCart,
                    iconTint = colors.accent,
                    title = "Pembelian",
                    subtitle = "Catat belanja bahan dan utang ke pemasok",
                    tag = "settings-purchases-row",
                    onClick = onOpenPurchases,
                )
            }
        }

        // Receipt behaviour: what is printed, in which time zone, with a live
        // sample of the contact row underneath the two switches.
        SettingsSection(title = "Struk", colors = colors) {
            SettingsGroup(colors = colors) {
                ToggleRow(
                    colors = colors,
                    title = "Tampilkan No HP toko",
                    subtitle = if (settings.showPhone && settings.phone.isNotBlank()) {
                        "Struk menampilkan ${settings.phone.trim()}"
                    } else {
                        "Baris No HP disembunyikan dari struk"
                    },
                    checked = settings.showPhone,
                    onCheckedChange = { onChange(settings.copy(showPhone = it)) },
                    tag = "settings-show-phone",
                )
                SettingsDivider(colors = colors)
                ToggleRow(
                    colors = colors,
                    title = "Tampilkan TikTok",
                    subtitle = if (settings.showTiktok && settings.tiktok.isNotBlank()) {
                        "Struk menampilkan " +
                            StoreSettings(tiktok = settings.tiktok).tiktokHandle
                    } else {
                        "Baris TikTok disembunyikan dari struk"
                    },
                    checked = settings.showTiktok,
                    onCheckedChange = { onChange(settings.copy(showTiktok = it)) },
                    tag = "settings-show-tiktok",
                )
                SettingsDivider(colors = colors)
                TimeZoneRow(
                    colors = colors,
                    settings = settings,
                    expanded = timeZoneExpanded,
                    onToggle = { timeZoneExpanded = !timeZoneExpanded },
                    onChange = onChange,
                )
            }
            ContactPreview(colors = colors, settings = settings)
        }

        SettingsSection(title = "Sinkronisasi", colors = colors) {
            SettingsGroup(colors = colors) {
                SettingsLinkRow(
                    colors = colors,
                    icon = Icons.Filled.CloudSync,
                    iconTint = colors.accent,
                    title = "Sinkronisasi & Backup Google Drive",
                    subtitle = "Sync antar-HP dan backup terjadwal ke Google Drive",
                    tag = "settings-google-drive-row",
                    onClick = onOpenBackup,
                )
                SettingsLinkRow(
                    colors = colors,
                    icon = Icons.Filled.Wifi,
                    iconTint = colors.accent,
                    title = "Pindahkan data ke HP lain",
                    subtitle = "Kirim lewat Wi-Fi lokal, tanpa internet",
                    tag = "settings-lan-row",
                    onClick = onOpenLanTransfer,
                )
            }
        }

        SettingsSection(title = "Lainnya", colors = colors) {
            SettingsGroup(colors = colors) {
                SettingsActionRow(
                    colors = colors,
                    icon = Icons.Filled.DeleteOutline,
                    iconTint = deleteTextColor(colors),
                    title = "Hapus pengaturan toko",
                    titleColor = deleteTextColor(colors),
                    tag = "settings-delete",
                    onClick = { confirmingDelete = true },
                )
            }
        }

        Text(
            text = "Perubahan langsung tersimpan di perangkat ini dan dipakai sebagai " +
                "header struk.",
            color = colors.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )
        // Last row: the running version, then empty space so the round `+`
        // of the bottom bar never covers it.
        if (appVersion.isNotBlank()) {
            Text(
                text = "Versi $appVersion",
                color = colors.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, top = 2.dp)
                    .testTag("settings-version"),
            )
        }
        Spacer(modifier = Modifier.height(72.dp))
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
                    "Nama toko, logo, no HP, TikTok, zona waktu, dan pilihan tampil akan " +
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

/** Samsung-style section: a small caps heading above a rounded group. */
@Composable
private fun SettingsSection(
    title: String,
    colors: OrderColors,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            color = colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp),
        )
        content()
    }
}

/** Rounded card that holds one or more rows separated by [SettingsDivider]. */
@Composable
private fun SettingsGroup(
    colors: OrderColors,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card),
    ) {
        content()
    }
}

@Composable
private fun SettingsDivider(colors: OrderColors) {
    HorizontalDivider(
        modifier = Modifier.padding(start = 56.dp),
        thickness = 1.dp,
        color = colors.divider,
    )
}

/** The three identity fields plus the logo summary, in one card. */
@Composable
private fun StoreIdentityCard(
    colors: OrderColors,
    settings: StoreSettings,
    shownText: (String, String) -> String,
    onChange: (StoreSettings) -> Unit,
    onTextChange: ((String, StoreSettings, String) -> Unit)?,
    onOpenLogo: () -> Unit,
) {
    SettingsGroup(colors = colors) {
        SettingsField(
            colors = colors,
            label = "Nama toko",
            value = shownText("settings-name", settings.name),
            placeholder = "Masukkan nama toko",
            onValueChange = { text ->
                val updated = settings.copy(name = text)
                if (onTextChange != null) {
                    onTextChange("settings-name", updated, text)
                } else {
                    onChange(updated)
                }
            },
            tag = "settings-name",
        )
        SettingsDivider(colors = colors)
        SettingsField(
            colors = colors,
            label = "No HP toko",
            value = shownText("settings-phone", settings.phone),
            placeholder = "Masukkan No HP toko",
            onValueChange = { input ->
                val text = input.filter { c -> c.isDigit() || c == '+' || c == '-' }
                val updated = settings.copy(phone = text)
                if (onTextChange != null) {
                    onTextChange("settings-phone", updated, text)
                } else {
                    onChange(updated)
                }
            },
            keyboardType = KeyboardType.Phone,
            tag = "settings-phone",
        )
        SettingsDivider(colors = colors)
        SettingsField(
            colors = colors,
            label = "Username TikTok",
            value = shownText("settings-tiktok", settings.tiktok),
            placeholder = "Masukkan username TikTok",
            onValueChange = { text ->
                val updated = settings.copy(tiktok = text)
                if (onTextChange != null) {
                    onTextChange("settings-tiktok", updated, text)
                } else {
                    onChange(updated)
                }
            },
            tag = "settings-tiktok",
        )
        SettingsDivider(colors = colors)
        StoreLogoRow(
            colors = colors,
            settings = settings,
            onOpen = onOpenLogo,
        )
    }
}

/** Time zone selector row inside the receipt group. */
@Composable
private fun TimeZoneRow(
    colors: OrderColors,
    settings: StoreSettings,
    expanded: Boolean,
    onToggle: () -> Unit,
    onChange: (StoreSettings) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag("settings-timezone-header"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Schedule,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(24.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Zona waktu tampilan",
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                )
                Text(
                    text = settings.timeZone.label,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
            Icon(
                imageVector = if (expanded) {
                    Icons.Filled.ExpandLess
                } else {
                    Icons.Filled.ExpandMore
                },
                contentDescription = if (expanded) {
                    "Sembunyikan pilihan zona waktu"
                } else {
                    "Tampilkan pilihan zona waktu"
                },
                tint = colors.textSecondary,
            )
        }
        if (expanded) {
            Column(modifier = Modifier.padding(bottom = 10.dp)) {
                Text(
                    text = "Data tersimpan dalam UTC; tanggal dan jam ditampilkan " +
                        "menurut zona ini.",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 56.dp, end = 14.dp),
                )
                TimeZoneSetting.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onChange(settings.copy(timeZone = option)) }
                            .padding(start = 48.dp)
                            .testTag("settings-timezone-${option.name.lowercase()}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = settings.timeZone == option,
                            onClick = { onChange(settings.copy(timeZone = option)) },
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
                    text = "Contoh: ${settings.timeZone.format(System.currentTimeMillis())}",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 56.dp, end = 14.dp),
                )
            }
        }
    }
}

/** Live sample of the receipt contact row, under the two show/hide switches. */
@Composable
private fun ContactPreview(colors: OrderColors, settings: StoreSettings) {
    // Same row as the receipt: TikTok on the left, the store phone on the
    // right. A preview that stacks them would not show what the customer
    // actually receives. The store name is not repeated here: it already
    // has its own field above.
    val tiktokRow = "TikTok: ${settings.tiktokHandle}"
        .takeIf { settings.showTiktok && settings.tiktok.isNotBlank() }
    val phoneRow = "WA: ${settings.phone.trim()}"
        .takeIf { settings.showPhone && settings.phone.isNotBlank() }
    if (tiktokRow == null && phoneRow == null) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = "Pratinjau kontak", color = colors.textSecondary, fontSize = 12.sp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings-contact-preview"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = tiktokRow.orEmpty(),
                color = colors.textSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = phoneRow.orEmpty(),
                color = colors.textSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Non-navigating row with a colored action label (e.g. delete). */
@Composable
private fun SettingsActionRow(
    colors: OrderColors,
    icon: ImageVector,
    iconTint: Color,
    title: String,
    titleColor: Color,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = title,
            color = titleColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Summary row; every logo change happens on the dedicated logo page. */
@Composable
private fun StoreLogoRow(
    colors: OrderColors,
    settings: StoreSettings,
    onOpen: () -> Unit,
) {
    val logo = remember(settings.logo) {
        LogoImage.decode(settings.logo)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("settings-logo-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (logo != null) {
            Image(
                bitmap = logo.asImageBitmap(),
                contentDescription = "Pratinjau logo toko",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .testTag("settings-logo-preview"),
            )
        } else {
            Icon(
                imageVector = Icons.Filled.Image,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "Logo toko", color = colors.textPrimary, fontSize = 15.sp)
            Text(
                text = when {
                    !settings.hasLogo -> "Belum ada logo; struk hanya berisi teks"
                    !settings.showLogo -> "Logo disembunyikan dari struk"
                    else -> "Logo tampil di atas judul struk"
                },
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Kelola logo toko",
            tint = colors.textSecondary,
        )
    }
}

/** Row that opens a dedicated page; the arrow says it navigates. */
@Composable
private fun SettingsLinkRow(
    colors: OrderColors,
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(24.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = colors.textPrimary, fontSize = 15.sp)
            Text(text = subtitle, color = colors.textSecondary, fontSize = 12.sp)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Buka $title",
            tint = colors.textSecondary,
        )
    }
}

/** Text input row inside a [SettingsGroup]; the card already supplies the surface. */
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(text = label, color = colors.textSecondary, fontSize = 12.sp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            cursorBrush = SolidColor(colors.accent),
            textStyle = TextStyle(color = colors.textPrimary, fontSize = 16.sp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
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
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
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
