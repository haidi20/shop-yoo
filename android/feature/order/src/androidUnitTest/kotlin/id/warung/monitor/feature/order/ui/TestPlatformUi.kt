package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext

/**
 * Binds the real Android platform seam around a composable under test.
 *
 * Screens in `commonMain` reach logo decoding and receipt sharing through
 * [LocalOrderPlatformUi]; without a host the no-op default applies and the
 * logo preview stays empty. Tests that assert on a decoded logo therefore
 * wrap their content in this provider, exactly like `AndroidOrderRoute` does
 * at runtime.
 */
@Composable
fun WithAndroidPlatformUi(content: @Composable () -> Unit) {
    val context = LocalContext.current
    CompositionLocalProvider(
        LocalOrderPlatformUi provides AndroidOrderPlatformUi(context),
        content = content,
    )
}
