package app.hikari.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import app.hikari.R
import app.hikari.data.DetailsLook
import app.hikari.data.GridLook
import app.hikari.data.AppSettings
import app.hikari.data.AppTheme
import app.hikari.data.ClassicAccents
import app.hikari.data.ColorMath
import app.hikari.data.ThemeColors
import app.hikari.data.ThemeFont
import app.hikari.data.ThemeMode
import app.hikari.data.isNightHour
import java.util.Calendar
import kotlinx.coroutines.delay

/** A soft accent. It is used sparingly: progress, badges, small highlights. [dark] is for the dark theme. */
@Immutable
data class Accent(val name: String, val dark: Color, val light: Color)

/** The classic accents: the quick swatches of «Оформление» and of the theme editor. */
val Accents = ClassicAccents.map { Accent(it.name, Color(it.dark), Color(it.light)) }

@Immutable
data class HikariColors(
    /** Soft accent for progress bars, badges and small highlights. */
    val accent: Color,
    val onAccent: Color,
    /** Primary call-to-action: white on dark, near-black on light. */
    val cta: Color,
    val onCta: Color,
    /** Translucent fill for secondary buttons and chips. */
    val soft: Color,
    val isDark: Boolean,
    val glass: Color,
    val glassBorder: Color,
    val cardScrim: Color,
    val success: Color,
)

private val DefaultColors = HikariColors(
    accent = Accents[0].dark,
    onAccent = Color(0xFF0B0B0C),
    cta = Color(0xFFF2F2F3),
    onCta = Color(0xFF0B0B0C),
    soft = Color(0x1AFFFFFF),
    isDark = true,
    glass = Color(0xE6121214),
    glassBorder = Color(0x14FFFFFF),
    cardScrim = Color(0xE6000000),
    success = Color(0xFF8FD19E),
)

val LocalHikariColors = staticCompositionLocalOf { DefaultColors }

/** The theme in use: [HikariTheme] provides it; the glass bars and the theme editor read it. */
val LocalAppTheme = staticCompositionLocalOf { AppTheme() }

object Hikari {
    val colors: HikariColors @Composable get() = LocalHikariColors.current
    val theme: AppTheme @Composable get() = LocalAppTheme.current
}

/**
 * Parts of the theme that plain code reads too: shapes made in `remember`, in draw blocks or in lazy-list
 * builders. [HikariTheme] keeps them in step with the settings; a read in composition recomposes on a change.
 */
object HikariLook {
    var cornerScale by mutableFloatStateOf(1f)
    var cardScale by mutableFloatStateOf(1f)

    /** «Оценка на постерах» and «Подпись под постером». */
    var posterScore by mutableStateOf(true)
    var posterSubtitle by mutableStateOf(true)

    /** «Сетка и карточки»: posters in a row, the gaps, the edges, the shape of the posters. */
    var grid by mutableStateOf(GridLook())

    /** «Страница аниме»: the header, the episodes, the order and the cover colours. */
    var details by mutableStateOf(DetailsLook())
}

/** A corner radius of [dp] in the roundness the user picked («Скругление»). */
fun corner(dp: Int): Dp = (dp * HikariLook.cornerScale).dp

/** The narrowest poster of a grid: [dp] in the card size the user picked. */
fun cardWidth(dp: Int): Dp = (dp * HikariLook.cardScale).dp

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) = Font(
    resId = res,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Manrope = FontFamily((200..800 step 100).map { variable(R.font.manrope, it) })

fun fontFamily(font: ThemeFont): FontFamily = when (font) {
    ThemeFont.MANROPE -> Manrope
    ThemeFont.SYSTEM -> FontFamily.SansSerif
    ThemeFont.SERIF -> FontFamily.Serif
    ThemeFont.MONO -> FontFamily.Monospace
}

/** The type scale of Hikari in [font], every weight moved by [weightDelta]. */
fun hikariTypography(font: ThemeFont = ThemeFont.MANROPE, weightDelta: Int = 0): Typography {
    val family = fontFamily(font)
    val weights = if (font == ThemeFont.MANROPE) 200..800 else 100..900
    fun style(size: Int, weight: Int, line: Int, spacing: Float = 0f) = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight((weight + weightDelta).coerceIn(weights)),
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = (if (font == ThemeFont.MONO) spacing.coerceAtLeast(0f) else spacing).sp,
    )
    return Typography(
        displayLarge = style(40, 800, 48, -1f),
        displayMedium = style(34, 800, 42, -0.8f),
        displaySmall = style(28, 800, 36, -0.6f),
        headlineLarge = style(28, 800, 34, -0.6f),
        headlineMedium = style(24, 800, 30, -0.5f),
        headlineSmall = style(20, 700, 26, -0.3f),
        titleLarge = style(18, 700, 24, -0.2f),
        titleMedium = style(16, 700, 22, -0.1f),
        titleSmall = style(14, 700, 20),
        bodyLarge = style(16, 500, 24),
        bodyMedium = style(14, 500, 20),
        bodySmall = style(12, 500, 16),
        labelLarge = style(14, 600, 20),
        labelMedium = style(12, 600, 16, 0.1f),
        labelSmall = style(11, 600, 14, 0.2f),
    )
}

val HikariTypography = hikariTypography()

/** Material shapes of Hikari, every radius times [scale]. */
fun hikariShapes(scale: Float = 1f): Shapes {
    fun r(dp: Int) = RoundedCornerShape((dp * scale).dp)
    return Shapes(extraSmall = r(8), small = r(12), medium = r(16), large = r(22), extraLarge = r(28))
}

val HikariShapes = hikariShapes()

/**
 * Neutral, calm palette. `primary` is white (dark) / near-black (light), so Material controls are monochrome;
 * the accent only appears where [HikariColors.accent] is used explicitly.
 */
fun hikariColorScheme(dark: Boolean, amoled: Boolean, accent: Accent): ColorScheme = if (dark) {
    val bg = if (amoled) Color.Black else Color(0xFF0B0B0C)
    darkColorScheme(
        primary = Color(0xFFF2F2F3),
        onPrimary = Color(0xFF0B0B0C),
        primaryContainer = Color(0xFF2A2A2F),
        onPrimaryContainer = Color(0xFFF2F2F3),
        inversePrimary = accent.light,
        secondary = Color(0xFFC4C4CA),
        onSecondary = Color(0xFF0B0B0C),
        secondaryContainer = Color(0xFF2A2A2F),
        onSecondaryContainer = Color(0xFFF2F2F3),
        tertiary = accent.dark,
        onTertiary = Color(0xFF0B0B0C),
        tertiaryContainer = accent.dark.copy(alpha = 0.18f),
        onTertiaryContainer = Color(0xFFF2F2F3),
        background = bg,
        onBackground = Color(0xFFF2F2F3),
        surface = bg,
        onSurface = Color(0xFFF2F2F3),
        surfaceVariant = if (amoled) Color(0xFF141416) else Color(0xFF1C1C1F),
        onSurfaceVariant = Color(0xFF9A9AA0),
        surfaceTint = Color.Transparent,
        surfaceBright = Color(0xFF2A2A2F),
        surfaceDim = bg,
        surfaceContainerLowest = if (amoled) Color.Black else Color(0xFF080809),
        surfaceContainerLow = if (amoled) Color(0xFF0A0A0B) else Color(0xFF101012),
        surfaceContainer = if (amoled) Color(0xFF0F0F11) else Color(0xFF141416),
        surfaceContainerHigh = if (amoled) Color(0xFF161618) else Color(0xFF1B1B1E),
        surfaceContainerHighest = if (amoled) Color(0xFF1E1E21) else Color(0xFF242428),
        outline = Color(0xFF3A3A40),
        outlineVariant = Color(0xFF2A2A2F),
        error = Color(0xFFF2A099),
        onError = Color(0xFF1B0D0B),
        errorContainer = Color(0xFF3A1F1C),
        onErrorContainer = Color(0xFFF9DAD6),
        inverseSurface = Color(0xFFF2F2F3),
        inverseOnSurface = Color(0xFF161618),
        scrim = Color.Black,
    )
} else {
    lightColorScheme(
        primary = Color(0xFF151517),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE4E4E8),
        onPrimaryContainer = Color(0xFF151517),
        inversePrimary = accent.dark,
        secondary = Color(0xFF45454C),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE4E4E8),
        onSecondaryContainer = Color(0xFF151517),
        tertiary = accent.light,
        onTertiary = Color.White,
        tertiaryContainer = accent.light.copy(alpha = 0.12f),
        onTertiaryContainer = Color(0xFF151517),
        background = Color(0xFFF6F6F7),
        onBackground = Color(0xFF151517),
        surface = Color(0xFFF6F6F7),
        onSurface = Color(0xFF151517),
        surfaceVariant = Color(0xFFEAEAED),
        onSurfaceVariant = Color(0xFF5F5F66),
        surfaceTint = Color.Transparent,
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFE6E6E9),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFBFBFC),
        surfaceContainer = Color(0xFFFFFFFF),
        surfaceContainerHigh = Color(0xFFEDEDF0),
        surfaceContainerHighest = Color(0xFFE5E5E9),
        outline = Color(0xFFC9C9CF),
        outlineVariant = Color(0xFFE1E1E5),
        error = Color(0xFFC0392B),
        onError = Color.White,
        errorContainer = Color(0xFFF8E1DE),
        onErrorContainer = Color(0xFF5B1A12),
        inverseSurface = Color(0xFF1C1C1F),
        inverseOnSurface = Color(0xFFF2F2F3),
        scrim = Color.Black,
    )
}

fun hikariColors(dark: Boolean, amoled: Boolean, accent: Color): HikariColors = if (dark) {
    DefaultColors.copy(
        accent = accent,
        glass = if (amoled) Color(0xEB000000) else Color(0xEB101012),
        soft = Color(0x1AFFFFFF),
    )
} else {
    HikariColors(
        accent = accent,
        onAccent = Color.White,
        cta = Color(0xFF151517),
        onCta = Color.White,
        soft = Color(0x0F000000),
        isDark = false,
        glass = Color(0xF2FFFFFF),
        glassBorder = Color(0x14000000),
        cardScrim = Color(0xE6000000),
        success = Color(0xFF2E7D4F),
    )
}

/** Colours of a theme ready to use: the Material scheme and the colours of Hikari. */
@Immutable
data class ResolvedTheme(val scheme: ColorScheme, val colors: HikariColors)

/**
 * The colours of [theme] in one mode. The default theme gives exactly the classic palette. The colours the
 * user picked are checked for contrast: text at least 4.5:1, secondary text, the accent and the buttons 3:1.
 * [wallpaperAccent] (Android 12+, «Цвет из обоев») takes the place of the accent.
 */
fun resolveTheme(theme: AppTheme, dark: Boolean, amoled: Boolean, wallpaperAccent: Color? = null): ResolvedTheme {
    val custom = if (dark) theme.dark else theme.light
    val accentDark = if (dark && wallpaperAccent != null) wallpaperAccent else Color(theme.accent)
    val accentLight = if (!dark && wallpaperAccent != null) wallpaperAccent else Color(theme.accentLight)
    val picked = if (dark) accentDark else accentLight
    var scheme = hikariColorScheme(dark, amoled, Accent(theme.name, accentDark, accentLight))
    val neutral = custom.background != null || custom.surface != null || custom.text != null
    if (neutral) scheme = scheme.rebuilt(custom, dark, amoled)
    if (theme.tint > 0f) scheme = scheme.tinted(picked, theme.tint, dark, amoled)
    val bg = scheme.background
    val accent = picked.atLeast(bg, 3.0)
    scheme = scheme.copy(
        onBackground = scheme.onBackground.atLeast(bg, 4.5),
        onSurface = scheme.onSurface.atLeast(scheme.surface, 4.5),
        onSurfaceVariant = scheme.onSurfaceVariant.atLeast(bg, 3.0),
        tertiary = accent,
        onTertiary = accent.readable(),
        tertiaryContainer = accent.copy(alpha = if (dark) 0.18f else 0.12f),
    )
    var colors = hikariColors(dark, amoled, accent).copy(onAccent = accent.readable())
    if (neutral || theme.tint > 0f) {
        val glass = when {
            dark && amoled -> Color.Black
            dark -> scheme.surfaceContainerLow
            else -> scheme.surfaceContainerLowest
        }
        colors = colors.copy(glass = glass.copy(alpha = colors.glass.alpha))
    }
    if (theme.glass != AppTheme.DEFAULT_GLASS) {
        val alpha = if (dark) theme.glass else (theme.glass + 0.03f).coerceAtMost(1f)
        colors = colors.copy(glass = colors.glass.copy(alpha = alpha))
    }
    if (!theme.glassBorder) colors = colors.copy(glassBorder = Color.Transparent)
    custom.cta?.let { value ->
        val cta = Color(value).atLeast(bg, 3.0)
        colors = colors.copy(cta = cta, onCta = cta.readable())
        scheme = scheme.copy(primary = cta, onPrimary = cta.readable())
    }
    val c = theme.colorful
    if (c > 0f) {
        val primary = scheme.primary.mix(accent, c)
        val cta = colors.cta.mix(accent, c)
        scheme = scheme.copy(
            primary = primary,
            onPrimary = primary.readable(),
            primaryContainer = scheme.primaryContainer.mix(accent, 0.22f * c),
            secondaryContainer = scheme.secondaryContainer.mix(accent, 0.3f * c),
        )
        colors = colors.copy(
            cta = cta,
            onCta = cta.readable(),
            soft = colors.soft.mix(accent.copy(alpha = if (dark) 0.2f else 0.14f), c),
        )
    }
    return ResolvedTheme(scheme, colors)
}

/** The neutral colours made again around the background, cards and text the user picked. */
private fun ColorScheme.rebuilt(o: ThemeColors, dark: Boolean, amoled: Boolean): ColorScheme {
    val bg = if (dark && amoled) Color.Black else o.background?.let { Color(it) } ?: background
    val ink = (o.text?.let { Color(it) } ?: onBackground).atLeast(bg, 4.5)
    val card = o.surface?.let { Color(it) }
    val secondary = ink.mix(bg, 0.2f)
    fun step(t: Float) = bg.mix(ink, t)
    return if (dark) {
        copy(
            primary = ink,
            onPrimary = ink.readable(),
            primaryContainer = step(0.13f),
            onPrimaryContainer = ink,
            secondary = secondary,
            onSecondary = secondary.readable(),
            secondaryContainer = step(0.13f),
            onSecondaryContainer = ink,
            onTertiaryContainer = ink,
            background = bg,
            onBackground = ink,
            surface = bg,
            onSurface = ink,
            surfaceVariant = card?.mix(ink, 0.03f) ?: step(0.07f),
            onSurfaceVariant = ink.mix(bg, 0.38f),
            surfaceBright = step(0.13f),
            surfaceDim = bg,
            surfaceContainerLowest = bg.mix(Color.Black, 0.3f),
            surfaceContainerLow = card?.mix(bg, 0.5f) ?: step(0.025f),
            surfaceContainer = card ?: step(0.045f),
            surfaceContainerHigh = card?.mix(ink, 0.03f) ?: step(0.07f),
            surfaceContainerHighest = card?.mix(ink, 0.07f) ?: step(0.11f),
            outline = step(0.2f),
            outlineVariant = step(0.13f),
            inverseSurface = ink,
            inverseOnSurface = step(0.05f),
        )
    } else {
        copy(
            primary = ink,
            onPrimary = ink.readable(),
            primaryContainer = step(0.08f),
            onPrimaryContainer = ink,
            secondary = secondary,
            onSecondary = secondary.readable(),
            secondaryContainer = step(0.08f),
            onSecondaryContainer = ink,
            onTertiaryContainer = ink,
            background = bg,
            onBackground = ink,
            surface = bg,
            onSurface = ink,
            surfaceVariant = card?.mix(ink, 0.05f) ?: step(0.05f),
            onSurfaceVariant = ink.mix(bg, 0.33f),
            surfaceBright = card ?: Color.White,
            surfaceDim = step(0.07f),
            surfaceContainerLowest = card ?: Color.White,
            surfaceContainerLow = (card ?: Color.White).mix(bg, 0.4f),
            surfaceContainer = card ?: Color.White,
            surfaceContainerHigh = step(0.04f),
            surfaceContainerHighest = step(0.075f),
            outline = step(0.2f),
            outlineVariant = step(0.09f),
            inverseSurface = ink.mix(bg, 0.05f),
            inverseOnSurface = bg,
        )
    }
}

/** Backgrounds and containers leaned to the accent by [t] («Оттенок фона»); AMOLED black stays black. */
private fun ColorScheme.tinted(accent: Color, t: Float, dark: Boolean, amoled: Boolean): ColorScheme {
    val back = t * if (dark) 0.12f else 0.06f
    val box = t * if (dark) 0.16f else 0.09f
    val black = dark && amoled
    fun b(c: Color) = if (black) c else c.mix(accent, back)
    fun x(c: Color) = c.mix(accent, box)
    return copy(
        background = b(background),
        surface = b(surface),
        surfaceDim = b(surfaceDim),
        surfaceContainerLowest = b(surfaceContainerLowest),
        surfaceVariant = x(surfaceVariant),
        surfaceBright = x(surfaceBright),
        surfaceContainerLow = x(surfaceContainerLow),
        surfaceContainer = x(surfaceContainer),
        surfaceContainerHigh = x(surfaceContainerHigh),
        surfaceContainerHighest = x(surfaceContainerHighest),
        primaryContainer = x(primaryContainer),
        secondaryContainer = x(secondaryContainer),
        outline = x(outline),
        outlineVariant = x(outlineVariant),
        inverseOnSurface = x(inverseOnSurface),
        onSurfaceVariant = onSurfaceVariant.mix(accent, 0.12f * t),
    )
}

private val Ink = Color(0xFF0B0B0C)

/** This colour moved towards [other] by [t] (in sRGB, alpha too). */
fun Color.mix(other: Color, t: Float): Color = Color(ColorMath.lerp(toArgb(), other.toArgb(), t))

/** Near-black or white — whichever reads better on this colour. */
fun Color.readable(): Color {
    val c = toArgb()
    return if (ColorMath.contrast(ColorMath.WHITE, c) >= ColorMath.contrast(Ink.toArgb(), c)) Color.White else Ink
}

/** This colour, lighter or darker if needed, to reach [ratio] against [background]. */
fun Color.atLeast(background: Color, ratio: Double): Color {
    val c = toArgb()
    val bg = background.toArgb()
    return if (ColorMath.contrast(c, bg) >= ratio) this else Color(ColorMath.ensureContrast(c, bg, ratio))
}

/** Whether the app is dark now: by the setting, the system or the clock («По расписанию»). */
@Composable
fun rememberIsDark(settings: AppSettings): Boolean {
    val system = isSystemInDarkTheme()
    return when (settings.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> system
        ThemeMode.SCHEDULE -> {
            val hour by produceState(currentHour()) {
                while (true) {
                    value = currentHour()
                    delay(60_000L - System.currentTimeMillis() % 60_000L)
                }
            }
            isNightHour(hour, settings.darkFromHour, settings.darkToHour)
        }
    }
}

private fun currentHour(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

/** Android 12+ with «Цвет из обоев»: the main colour of the wallpaper palette; null otherwise. */
@Composable
private fun wallpaperAccent(enabled: Boolean, dark: Boolean): Color? {
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val context = LocalContext.current
    return remember(context, dark) {
        (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
    }
}

/**
 * The theme of Hikari from [settings]: colours, type, shapes, the scale of the interface ([scaleUi] — the
 * player keeps its own sizes) and the values plain code reads ([HikariLook]).
 */
@Composable
fun HikariTheme(settings: AppSettings = AppSettings(), scaleUi: Boolean = true, content: @Composable () -> Unit) {
    val dark = rememberIsDark(settings)
    val theme = settings.theme
    val wallpaper = wallpaperAccent(theme.wallpaper, dark)
    val resolved = remember(theme, dark, settings.amoled, wallpaper) { resolveTheme(theme, dark, settings.amoled, wallpaper) }
    val accent by animateColorAsState(resolved.colors.accent, tween(400), label = "accent")
    val typography = remember(theme.font, theme.weight) { hikariTypography(theme.font, theme.weight) }
    val shapes = remember(theme.corners) { hikariShapes(theme.corners) }
    val cards = settings.cardSize.scale
    SideEffect {
        HikariLook.cornerScale = theme.corners
        HikariLook.cardScale = cards
        HikariLook.posterScore = settings.posterScore
        HikariLook.posterSubtitle = settings.posterSubtitle
        HikariLook.grid = settings.grid
        HikariLook.details = settings.details
    }
    val base = LocalDensity.current
    val ui = if (scaleUi) theme.uiScale else 1f
    val text = if (scaleUi) theme.textScale else 1f
    val density = remember(base, ui, text) {
        if (ui == 1f && text == 1f) base else Density(base.density * ui, base.fontScale * text)
    }
    CompositionLocalProvider(
        LocalHikariColors provides resolved.colors.copy(accent = accent),
        LocalAppTheme provides theme,
        LocalDensity provides density,
    ) {
        MaterialTheme(colorScheme = resolved.scheme, typography = typography, shapes = shapes) {
            CompositionLocalProvider(LocalContentColor provides resolved.scheme.onBackground, content = content)
        }
    }
}

/** Turns an arbitrary colour (for example one picked from a cover) into a calm accent. */
fun calmAccent(color: Color, dark: Boolean): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(color.toArgb(), hsl)
    hsl[1] = hsl[1].coerceAtMost(0.42f)
    hsl[2] = if (dark) 0.74f else 0.38f
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Accent override used by the details screen (a soft colour taken from the cover). */
@Composable
fun AccentOverride(color: Color?, content: @Composable () -> Unit) {
    if (color == null) {
        content()
        return
    }
    val base = Hikari.colors
    val animated by animateColorAsState(calmAccent(color, base.isDark), tween(500), label = "overrideAccent")
    CompositionLocalProvider(LocalHikariColors provides base.copy(accent = animated), content = content)
}
