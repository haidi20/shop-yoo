package id.warung.monitor.feature.order.ui

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.data.LogoImage
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import java.io.File

/** Destructive action color, readable on both themes with white text. */
private val DeleteRed = Color(0xFFD32F2F)

/**
 * Store identity used on the receipt header.
 *
 * The two switches only hide a row on the receipt; the typed value stays so it
 * can be shown again. There is no save button: every edit is reported through
 * [onChange], and the caller debounces it into the local database. [onDelete]
 * removes the row so the app falls back to the default store identity. The
 * logo comes from the gallery or the camera and is stored with the same row;
 * its own switch hides it on the receipt without deleting it.
 */
@Composable
fun StoreSettingsScreen(
    settings: StoreSettings,
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onChange: (StoreSettings) -> Unit,
    onLeave: () -> Unit = {},
    onDelete: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    fun applyPickedLogo(uri: Uri) {
        LogoImage.loadPng(context, uri)?.let { png ->
            // A new logo is meant to be seen, so choosing one turns the switch on.
            onChange(settings.copy(logo = png, showLogo = true))
        }
    }
    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        uri?.let(::applyPickedLogo)
    }
    // The camera app writes into a FileProvider URI in the app cache; the file
    // is read back here and deleted afterwards either way.
    var cameraTarget by remember { mutableStateOf<File?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { captured ->
        val file = cameraTarget
        cameraTarget = null
        if (captured && file != null) {
            applyPickedLogo(
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
            )
        }
        file?.delete()
    }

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
            value = settings.name,
            placeholder = "Cemilin Pempek Samarinda",
            onValueChange = { onChange(settings.copy(name = it)) },
            tag = "settings-name",
        )
        SettingsField(
            colors = colors,
            label = "No HP toko",
            value = settings.phone,
            placeholder = "0812...",
            onValueChange = { input ->
                onChange(
                    settings.copy(
                        phone = input.filter { c -> c.isDigit() || c == '+' || c == '-' },
                    ),
                )
            },
            keyboardType = KeyboardType.Phone,
            tag = "settings-phone",
        )
        SettingsField(
            colors = colors,
            label = "Username TikTok",
            value = settings.tiktok,
            placeholder = "@cemilinpempek",
            onValueChange = { onChange(settings.copy(tiktok = it)) },
            tag = "settings-tiktok",
        )
        StoreLogoCard(
            colors = colors,
            settings = settings,
            onPickGallery = {
                galleryPicker.launch(
                    PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly,
                    ),
                )
            },
            onTakePhoto = {
                val dir = File(context.cacheDir, "logos").apply { mkdirs() }
                val file = File(dir, "logo_${System.currentTimeMillis()}.jpg")
                cameraTarget = file
                cameraLauncher.launch(
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
                )
            },
            onRemove = { onChange(settings.copy(logo = null)) },
        )
        ToggleRow(
            colors = colors,
            title = "Tampilkan logo di struk",
            subtitle = if (settings.showsLogoOnReceipt) {
                "Logo tampil di atas judul struk"
            } else {
                "Logo disembunyikan dari struk"
            },
            checked = settings.showLogo,
            onCheckedChange = { onChange(settings.copy(showLogo = it)) },
            tag = "settings-show-logo",
        )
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
        ToggleRow(
            colors = colors,
            title = "Tampilkan TikTok",
            subtitle = if (settings.showTiktok && settings.tiktok.isNotBlank()) {
                "Struk menampilkan ${StoreSettings(tiktok = settings.tiktok).tiktokHandle}"
            } else {
                "Baris TikTok disembunyikan dari struk"
            },
            checked = settings.showTiktok,
            onCheckedChange = { onChange(settings.copy(showTiktok = it)) },
            tag = "settings-show-tiktok",
        )
        Text(
            text = "Perubahan langsung tersimpan ke database lokal.",
            color = colors.textSecondary,
            fontSize = 12.sp,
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
                        .clickable { onChange(settings.copy(timeZone = option)) }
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
                text = settings.receiptTitle,
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (settings.showTiktok && settings.tiktok.isNotBlank()) {
                Text(
                    text = "TikTok : ${settings.tiktokHandle}",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
            if (settings.showPhone && settings.phone.isNotBlank()) {
                Text(
                    text = "No HP Toko : ${settings.phone.trim()}",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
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

/**
 * Logo row: preview of the stored PNG plus pick/remove actions.
 *
 * The logo is optional; without one the receipt keeps its text-only header.
 */
@Composable
private fun StoreLogoCard(
    colors: OrderColors,
    settings: StoreSettings,
    onPickGallery: () -> Unit,
    onTakePhoto: () -> Unit,
    onRemove: () -> Unit,
) {
    val logo = remember(settings.logo) {
        LogoImage.decode(settings.logo)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "Logo toko", color = colors.textPrimary, fontSize = 15.sp)
            Text(
                text = when {
                    !settings.hasLogo -> "Belum ada logo; struk hanya berisi teks"
                    settings.showLogo -> "Logo tampil di atas judul struk"
                    else -> "Logo disembunyikan dari struk"
                },
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
        }
        if (logo != null) {
            Image(
                bitmap = logo.asImageBitmap(),
                contentDescription = "Pratinjau logo toko",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .testTag("settings-logo-preview"),
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.testTag("settings-logo-remove"),
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Hapus logo toko",
                    tint = colors.textSecondary,
                )
            }
        }
        IconButton(
            onClick = onPickGallery,
            modifier = Modifier.testTag("settings-logo-pick"),
        ) {
            Icon(
                imageVector = Icons.Filled.AddPhotoAlternate,
                contentDescription = "Pilih logo dari galeri",
                tint = colors.accent,
            )
        }
        IconButton(
            onClick = onTakePhoto,
            modifier = Modifier.testTag("settings-logo-camera"),
        ) {
            Icon(
                imageVector = Icons.Filled.CameraAlt,
                contentDescription = "Ambil foto logo",
                tint = colors.accent,
            )
        }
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
