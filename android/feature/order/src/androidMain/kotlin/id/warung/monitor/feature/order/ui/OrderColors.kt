package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Order screen palette for one theme. Dark values come from the WhatsApp
 * Business reference; light values keep the same roles with readable contrast.
 */
@Immutable
data class OrderColors(
    val background: Color,
    val card: Color,
    val surfaceElevated: Color,
    val inputBox: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val disabledContainer: Color,
    val disabledContent: Color,
    val onAccent: Color,
)

val DarkOrderColors = OrderColors(
    background = Color(0xFF0B0B0B),
    card = Color(0xFF171717),
    surfaceElevated = Color(0xFF232323),
    inputBox = Color(0xFF262626),
    divider = Color(0xFF282828),
    textPrimary = Color(0xFFF5F5F5),
    textSecondary = Color(0xFF8E8E93),
    accent = Color(0xFF25D366),
    disabledContainer = Color(0xFF222222),
    disabledContent = Color(0xFF666666),
    onAccent = Color(0xFF0B0B0B),
)

val LightOrderColors = OrderColors(
    background = Color(0xFFF7F7F5),
    card = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFEDEDEA),
    inputBox = Color(0xFFF1F1EE),
    divider = Color(0xFFE2E2DE),
    textPrimary = Color(0xFF111111),
    textSecondary = Color(0xFF6B6B70),
    accent = Color(0xFF128C4A),
    disabledContainer = Color(0xFFE4E4E0),
    disabledContent = Color(0xFF9A9A9A),
    onAccent = Color(0xFFFFFFFF),
)
