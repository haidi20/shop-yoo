package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.warung.monitor.core.ui.theme.MonitorTheme

/**
 * Cross-platform entry point of the order feature.
 *
 * Android passes its full implementation through [content]; iOS uses the
 * default foundation screen until the order UI moves to commonMain.
 */
@Composable
fun OrderRoute(
    appVersion: String = "",
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable (String, Boolean, () -> Unit) -> Unit = { version, dark, toggle ->
        OrderRouteFoundation(
            appVersion = version,
            darkTheme = dark,
            onToggleTheme = toggle,
            modifier = modifier,
        )
    },
) {
    MonitorTheme(darkTheme = darkTheme) {
        content(appVersion, darkTheme, onToggleTheme)
    }
}

@Composable
private fun OrderRouteFoundation(
    appVersion: String,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "Invois",
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Fondasi order lintas platform aktif",
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            if (appVersion.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Versi $appVersion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onToggleTheme) {
                Text(if (darkTheme) "Mode terang" else "Mode gelap")
            }
        }
    }
}
