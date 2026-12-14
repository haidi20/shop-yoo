package id.warung.monitor.core.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * Resolves the effective theme: the saved user choice wins, otherwise the app
 * starts dark (product default) and only follows the system when the user
 * explicitly asks for the system setting.
 */
fun resolveDarkTheme(savedChoice: ThemeChoice?, isSystemDark: Boolean): Boolean =
    when (savedChoice) {
        ThemeChoice.Light -> false
        ThemeChoice.Dark -> true
        ThemeChoice.System -> isSystemDark
        null -> true
    }

/** Persisted appearance choice; `null` (no choice yet) means dark. */
enum class ThemeChoice { Light, Dark, System }

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F6F4A),
    secondary = Color(0xFF4C6358),
    tertiary = Color(0xFF3D6373),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8BD5B0),
    secondary = Color(0xFFB3CCBE),
    tertiary = Color(0xFFA5CCDB),
)

/**
 * Material 3 theme with dynamic colour on Android 12+ and a fixed fallback.
 *
 * Defaults to dark: the MVP starts in dark mode regardless of the system
 * setting. Pass [darkTheme] = false for light mode; callers can use
 * [resolveDarkTheme] when a saved choice exists.
 */
@Composable
fun MonitorTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
