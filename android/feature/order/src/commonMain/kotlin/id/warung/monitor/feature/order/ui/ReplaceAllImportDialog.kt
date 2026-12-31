package id.warung.monitor.feature.order.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag

/**
 * Confirms the `ReplaceAll` import, which ignores the local timestamps.
 *
 * Shared so Android and iOS ask the same question with the same wording: this
 * is the one import that can overwrite a newer local row.
 */
@Composable
fun ReplaceAllImportDialog(
    darkTheme: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Timpa dengan kiriman?") },
        text = {
            Text(
                "Baris pesanan, katalog, dan pembelian yang ada di kiriman akan menimpa " +
                    "punya HP ini, termasuk yang lebih baru. Data lain di HP ini tetap, " +
                    "tidak ada yang dihapus. Tindakan ini tidak bisa dibatalkan.",
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("lan-replace-confirm"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFD32F2F),
                    contentColor = Color.White,
                ),
            ) { Text("Timpa") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("lan-replace-cancel"),
            ) { Text("Batal") }
        },
    )
}