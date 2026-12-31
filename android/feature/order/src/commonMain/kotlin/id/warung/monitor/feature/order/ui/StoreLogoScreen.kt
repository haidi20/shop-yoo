package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.StoreSettings

/** Destructive action color, readable on both themes with white text. */
private val LogoDeleteRed = Color(0xFFD32F2F)

/**
 * Dedicated create/read/update/delete page for the store logo.
 *
 * Create and update come from the gallery or the camera, read is the round
 * preview, and delete removes the stored PNG. The show/hide switch writes the
 * same `store_settings` row through [onChange], so the receipt follows
 * immediately. The Home avatar opens this page.
 */
@Composable
fun StoreLogoScreen(
    settings: StoreSettings,
    darkTheme: Boolean = true,
    onChange: (StoreSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Tests and previews that pass a logo without a platform host still get a
    // preview, because the test environment has no BitmapFactory seam bound.
    val platform = LocalOrderPlatformUi.current
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    val logo = remember(settings.logo, platform) { settings.logo?.let(platform::decodeLogo) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    val picker = platform.rememberLogoPicker { png ->
        // A new logo is meant to be seen, so choosing one turns the switch on.
        onChange(settings.copy(logo = png, showLogo = true))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
            .testTag("store-logo-screen"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("logo-back")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = "Logo toko",
                color = colors.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .padding(vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated),
                contentAlignment = Alignment.Center,
            ) {
                if (logo != null) {
                    Image(
                        bitmap = logo,
                        contentDescription = "Logo toko",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("logo-preview"),
                    )
                } else {
                    Text(
                        text = settings.name.trim().firstOrNull()?.uppercase() ?: "?",
                        color = colors.textSecondary,
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                text = settings.name.trim().ifBlank { "Warung" },
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = when {
                    !settings.hasLogo -> "Belum ada logo"
                    settings.showLogo -> "Logo tampil di struk"
                    else -> "Logo disembunyikan dari struk"
                },
                color = colors.textSecondary,
                fontSize = 13.sp,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = picker.pickGallery,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("logo-pick-gallery"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Filled.AddPhotoAlternate,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Galeri",
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Button(
                onClick = picker.takePhoto,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("logo-pick-camera"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Filled.CameraAlt,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Kamera",
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Tampilkan logo di struk",
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                )
                Text(
                    text = "Perubahan langsung tersimpan ke database lokal",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
            Switch(
                checked = settings.showLogo,
                onCheckedChange = { onChange(settings.copy(showLogo = it)) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onAccent,
                    checkedTrackColor = colors.accent,
                ),
                modifier = Modifier.testTag("logo-show-switch"),
            )
        }
        HorizontalDivider(color = colors.divider, thickness = 1.dp)
        Button(
            onClick = { confirmingDelete = true },
            enabled = settings.hasLogo,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("logo-delete"),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = LogoDeleteRed,
                contentColor = Color.White,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent,
            ),
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "Hapus logo",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Text(
            text = "Logo disimpan di perangkat ini dan dipakai di header struk.",
            color = colors.textSecondary,
            fontSize = 12.sp,
        )
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Hapus logo?") },
            text = { Text("Logo toko dihapus dari perangkat dan tidak bisa dikembalikan.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingDelete = false
                        onChange(settings.copy(logo = null))
                    },
                    modifier = Modifier.testTag("logo-delete-confirm"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LogoDeleteRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text("Batal", color = colors.textPrimary)
                }
            },
        )
    }
}
