package id.warung.monitor.core.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeChoiceTest {

    @Test
    fun no_saved_choice_starts_dark_even_when_system_is_light() {
        assertTrue(resolveDarkTheme(savedChoice = null, isSystemDark = false))
    }

    @Test
    fun saved_light_choice_overrides_a_dark_system() {
        assertFalse(resolveDarkTheme(savedChoice = ThemeChoice.Light, isSystemDark = true))
    }

    @Test
    fun saved_dark_choice_overrides_a_light_system() {
        assertTrue(resolveDarkTheme(savedChoice = ThemeChoice.Dark, isSystemDark = false))
    }

    @Test
    fun system_choice_follows_the_platform() {
        assertTrue(resolveDarkTheme(savedChoice = ThemeChoice.System, isSystemDark = true))
        assertFalse(resolveDarkTheme(savedChoice = ThemeChoice.System, isSystemDark = false))
    }
}
