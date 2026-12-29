package id.warung.monitor.feature.settings.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupViewModel

/**
 * Stateful entry point for Google Drive sync and backup.
 *
 * AppAuth redirects through Custom Tabs; the result is exchanged in the
 * view model and persisted by the controller. No token ever reaches the UI.
 */
@Composable
fun BackupRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: GoogleDriveBackupViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        viewModel.completeAuthorization(result.resultCode, result.data)
    }

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    BackupScreen(
        state = state,
        onBack = onBack,
        onConnect = {
            val intent = viewModel.authorizationIntent()
            if (intent != null) {
                runCatching { launcher.launch(intent) }
            }
        },
        onDisconnect = viewModel::disconnectAccount,
        onSyncNow = viewModel::syncNow,
        onBackupNow = viewModel::backupNow,
        onSetFrequency = viewModel::setBackupFrequency,
        onSetEnabled = viewModel::setBackupEnabled,
        onSetWifiOnly = viewModel::setWifiOnly,
        onSetDeviceLabel = viewModel::setDeviceLabel,
        onCopyError = { message -> copyBackupError(context, message) },
        onDismissMessage = viewModel::dismissMessage,
        modifier = modifier,
    )
}

internal fun copyBackupError(context: Context, message: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Error backup ShopYoo", message))
}
