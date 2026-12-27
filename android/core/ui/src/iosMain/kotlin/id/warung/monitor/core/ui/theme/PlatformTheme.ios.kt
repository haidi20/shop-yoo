package id.warung.monitor.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

@Composable
internal actual fun platformColorScheme(darkTheme: Boolean): ColorScheme =
    fixedColorScheme(darkTheme)
