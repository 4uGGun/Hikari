package app.hikari

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.data.AppSettings
import app.hikari.data.AppTheme
import app.hikari.data.ColorMath
import app.hikari.data.ThemeColors
import app.hikari.data.ThemeMode
import app.hikari.data.ThemePresets
import app.hikari.data.isDark
import app.hikari.ui.theme.Accents
import app.hikari.ui.theme.hikariColorScheme
import app.hikari.ui.theme.hikariColors
import app.hikari.ui.theme.resolveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Colours of the themes: the classic looks keep the classic palette, colours picked by hand stay readable. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class ThemeColorsTest {
    /** Every colour of the scheme as ARGB hex, so two schemes compare colour by colour. */
    private fun ColorScheme.all(): List<String> = listOf(
        primary, onPrimary, primaryContainer, onPrimaryContainer, inversePrimary,
        secondary, onSecondary, secondaryContainer, onSecondaryContainer,
        tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
        background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant, surfaceTint,
        inverseSurface, inverseOnSurface, error, onError, errorContainer, onErrorContainer,
        outline, outlineVariant, scrim, surfaceBright, surfaceDim,
        surfaceContainerLowest, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
    ).map { Integer.toHexString(it.toArgb()) }

    @Test
    fun classicLooksKeepTheClassicPalette() {
        for (dark in listOf(true, false)) for (amoled in listOf(false, true)) {
            Accents.forEachIndexed { i, accent ->
                val resolved = resolveTheme(AppTheme.classic(i), dark, amoled)
                val what = "${accent.name}, dark = $dark, amoled = $amoled"
                assertEquals(what, hikariColorScheme(dark, amoled, accent).all(), resolved.scheme.all())
                assertEquals(what, hikariColors(dark, amoled, if (dark) accent.dark else accent.light), resolved.colors)
            }
        }
    }

    @Test
    fun pickedColoursStayReadable() {
        val clash = AppTheme(
            name = "Плохие цвета",
            accent = 0xFF151515,
            accentLight = 0xFFF0F0F0,
            colorful = 1f,
            tint = 1f,
            dark = ThemeColors(background = 0xFF202020, surface = 0xFF242424, text = 0xFF303030, cta = 0xFF262626),
            light = ThemeColors(background = 0xFFFAFAFA, surface = 0xFFFFFFFF, text = 0xFFEEEEEE, cta = 0xFFF2F2F2),
        )
        for (theme in ThemePresets + clash) for (dark in listOf(true, false)) for (amoled in listOf(false, true)) {
            val scheme = resolveTheme(theme, dark, amoled).scheme
            val bg = scheme.background.toArgb()
            val what = "${theme.name}, dark = $dark, amoled = $amoled"
            assertTrue(what, ColorMath.contrast(scheme.onBackground.toArgb(), bg) >= 4.5)
            assertTrue(what, ColorMath.contrast(scheme.onSurface.toArgb(), scheme.surface.toArgb()) >= 4.5)
            assertTrue(what, ColorMath.contrast(scheme.onSurfaceVariant.toArgb(), bg) >= 3.0)
            assertTrue(what, ColorMath.contrast(scheme.tertiary.toArgb(), bg) >= 3.0)
        }
    }

    @Test
    fun darkModeFollowsTheSettingAndTheClock() {
        val night = AppSettings(themeMode = ThemeMode.SCHEDULE, darkFromHour = 21, darkToHour = 7)
        assertTrue(night.isDark(systemDark = false, hour = 23))
        assertTrue(night.isDark(systemDark = false, hour = 3))
        assertFalse(night.isDark(systemDark = true, hour = 12))
        assertTrue(AppSettings(themeMode = ThemeMode.DARK).isDark(systemDark = false, hour = 12))
        assertFalse(AppSettings(themeMode = ThemeMode.LIGHT).isDark(systemDark = true, hour = 23))
        assertTrue(AppSettings(themeMode = ThemeMode.SYSTEM).isDark(systemDark = true, hour = 12))
        assertFalse(AppSettings(themeMode = ThemeMode.SYSTEM).isDark(systemDark = false, hour = 23))
    }
}
