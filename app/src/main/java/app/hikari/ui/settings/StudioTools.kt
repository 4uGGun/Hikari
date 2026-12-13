package app.hikari.ui.settings

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SettingsSuggest
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hikari.data.AccentPair
import app.hikari.data.AppSettings
import app.hikari.data.AppTheme
import app.hikari.data.ClassicAccents
import app.hikari.data.ExtraAccents
import app.hikari.data.MyScorePlace
import app.hikari.data.PlayPlace
import app.hikari.ui.components.Pill
import app.hikari.data.StudioPlace
import app.hikari.data.RelatedCards
import app.hikari.data.ActionsPlace
import androidx.compose.material.icons.rounded.Tune
import app.hikari.data.FilterPlacement
import app.hikari.data.EpisodeStyle
import app.hikari.data.EpisodeNames
import app.hikari.data.DetailsOrder
import app.hikari.data.DetailsLook
import app.hikari.data.DetailsHeader
import app.hikari.data.CoverTint
import app.hikari.data.GridDensity
import app.hikari.data.GridLook
import app.hikari.data.HomeSection
import app.hikari.data.Motion
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.data.PosterCaption
import app.hikari.data.SavedLook
import app.hikari.data.SavedLooks
import app.hikari.data.SeasonEffect
import app.hikari.data.StudioLook
import app.hikari.data.ThemeColors
import app.hikari.data.ThemeFont
import app.hikari.data.ThemeGenerator
import app.hikari.data.ThemeIntensity
import app.hikari.data.ThemeMode
import app.hikari.data.ThemePresets
import app.hikari.data.ThemeWords
import app.hikari.data.argbLong
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.ResolvedTheme
import app.hikari.ui.theme.SeasonEffects
import app.hikari.ui.theme.corner
import app.hikari.ui.theme.fontFamily
import app.hikari.ui.theme.readable
import app.hikari.ui.theme.resolveTheme
import java.util.Calendar
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The steps of the studio, as in the wizard: one at a time under the preview, swiped or picked on the strip.
 * [page] is the screen of the preview that shows the step best.
 */
internal enum class StudioSection(
    val title: String,
    val hint: String,
    val page: PreviewPage,
    /** 0 — the theme, 1 — the layout, 2 — the anime page, 3 — «Мои темы»: a line on the strip between groups. */
    val group: Int = 0,
    /** The part of the phone that glows when an option of the step is tapped: it shows what changed. */
    val target: StudioTarget? = null,
) {
    READY("Готовые", "Начните с готовой темы или подберите за 30 секунд", PreviewPage.HOME),
    ACCENT("Акцент", "Им окрасятся кнопки, прогресс и отметки", PreviewPage.HOME, target = StudioTarget.ACCENT),
    INTENSITY("Сила цвета", "От спокойного серого до сочного цветного фона", PreviewPage.TITLE, target = StudioTarget.BUTTON),
    COLORS("Свои цвета", "Фон, карточки, текст и кнопки — нажмите и меняйте", PreviewPage.TITLE),
    CORNERS("Углы", "Карточки, кнопки, поля и окна", PreviewPage.HOME, target = StudioTarget.CARD),
    GLASS("Стекло", "Нижняя панель и плавающие кнопки поверх постеров", PreviewPage.HOME, target = StudioTarget.GLASS),
    FONT("Шрифт", "Начертание и насыщенность текста", PreviewPage.SETTINGS, target = StudioTarget.TEXT),
    SIZE("Размер", "Текст и весь интерфейс; плеер не меняется", PreviewPage.TITLE, target = StudioTarget.TEXT),
    EFFECTS("Эффекты", "Поверх экранов; касания проходят сквозь них", PreviewPage.HOME),
    MOTION("Анимации", "Переходы между экранами и появление панели", PreviewPage.HOME),
    MODE("Режим", "Так будет во всём приложении", PreviewPage.SETTINGS),
    HOME("Главная", "Какие ряды над лентой и в каком порядке", PreviewPage.HOME, group = 1),
    POSTERS("Постеры", "Форма постера и его углы", PreviewPage.HOME, group = 1, target = StudioTarget.POSTER),
    CAPTION("Название", "Где название, сколько строк и что ещё на постере", PreviewPage.HOME, group = 1, target = StudioTarget.POSTER),
    GRID("Сетка", "Сколько постеров в ряду, плотность и полки", PreviewPage.HOME, group = 1, target = StudioTarget.POSTER),
    SPACING("Отступы", "Точно: между постерами, рядами и от краёв", PreviewPage.HOME, group = 1, target = StudioTarget.POSTER),
    FILTERS("Фильтры", "Где кнопка фильтров каталога на Главной", PreviewPage.HOME, group = 1, target = StudioTarget.FILTERS),
    BAR("Панель", "Нижняя панель с вкладками", PreviewPage.HOME, group = 1, target = StudioTarget.GLASS),
    PAGE_HEADER("Шапка", "Верх страницы аниме: баннер, постер и название", PreviewPage.TITLE, group = 2, target = StudioTarget.BANNER),
    PAGE_TITLE("Постер", "Размер постера и названия, значки под ним", PreviewPage.TITLE, group = 2, target = StudioTarget.POSTER),
    PAGE_ORDER("Описание", "Порядок блоков, длина описания, студия и оценки", PreviewPage.TITLE, group = 2),
    PAGE_EPISODES("Серии", "Как выглядят серии на странице аниме", PreviewPage.EPISODES, group = 2, target = StudioTarget.EPISODES),
    PAGE_BUTTONS("Кнопки", "Shikimori, «Поделиться» и «Где смотреть», плавающая «Смотреть»", PreviewPage.TITLE, group = 2),
    PAGE_COVER("Цвет обложки", "Страница аниме в цветах его постера", PreviewPage.TITLE, group = 2, target = StudioTarget.BACKGROUND),
    MINE("Мои темы", "Сохраните, поделитесь или вставьте код темы", PreviewPage.HOME, group = 3),
}

/** The colours one can set by hand, separately for the light and the dark theme. */
internal enum class ColorSlot(val title: String, val description: String) {
    BACKGROUND("Фон", "Под всеми экранами"),
    SURFACE("Карточки", "Плашки, группы и поля"),
    TEXT("Текст", "Заголовки и основной текст"),
    CTA("Кнопки", "Главные кнопки и переключатели"),
}

internal fun ThemeColors.colorOf(slot: ColorSlot): Long? = when (slot) {
    ColorSlot.BACKGROUND -> background
    ColorSlot.SURFACE -> surface
    ColorSlot.TEXT -> text
    ColorSlot.CTA -> cta
}

internal fun ThemeColors.with(slot: ColorSlot, value: Long?): ThemeColors = when (slot) {
    ColorSlot.BACKGROUND -> copy(background = value)
    ColorSlot.SURFACE -> copy(surface = value)
    ColorSlot.TEXT -> copy(text = value)
    ColorSlot.CTA -> copy(cta = value)
}

internal fun AppTheme.colorsOf(dark: Boolean): ThemeColors = if (dark) this.dark else light

internal fun AppTheme.withColors(dark: Boolean, colors: ThemeColors): AppTheme =
    if (dark) copy(dark = colors) else copy(light = colors)

/** What a colour looks like now: the user's own one, or the theme's when there is none. */
internal fun slotColor(r: ResolvedTheme, slot: ColorSlot): Color = when (slot) {
    ColorSlot.BACKGROUND -> r.scheme.background
    ColorSlot.SURFACE -> r.scheme.surfaceContainer
    ColorSlot.TEXT -> r.scheme.onBackground
    ColorSlot.CTA -> r.colors.cta
}

/** What the colour editor has open: the own accent or one of the colours of the mode. */
internal sealed interface ColorFocus {
    data object Accent : ColorFocus
    data class Slot(val slot: ColorSlot) : ColorFocus
}

/** A change of the look: [key] merges the quick moves of one control into one step of «Отменить». */
internal typealias LookEdit = (key: String?, block: (StudioLook) -> StudioLook) -> Unit

/** A change of the theme only. */
internal fun LookEdit.themeOnly(key: String? = null, block: (AppTheme) -> AppTheme) = this(key) { it.copy(theme = block(it.theme)) }

/** A light tick under the finger when a choice changes. */
@Composable
internal fun rememberTick(): () -> Unit {
    val haptic = LocalHapticFeedback.current
    return remember(haptic) { { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } }
}

/** A big choice: a card with a picture on top and a word under it; the chosen one has a frame and a tick. */
@Composable
internal fun ChoiceCard(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    picture: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(corner(18))
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .clip(shape)
            .background(if (selected) Hikari.colors.soft else scheme.surfaceContainerHigh)
            .border(if (selected) 2.dp else 1.dp, if (selected) scheme.onSurface else scheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            picture()
            if (selected) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, null, tint = scheme.surface, modifier = Modifier.size(13.dp)) }
            }
        }
        Spacer(Modifier.height(5.dp))
        // One line that shrinks to fit: a long word is never broken in the middle.
        BasicText(
            title,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = scheme.onSurface,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelMedium.fontSize, stepSize = 0.5.sp),
            modifier = Modifier.fillMaxWidth(),
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Cards in a row of equal width and height. */
@Composable
internal fun CardRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** A card of a [CardRow]: an equal share of the row, as tall as the tallest card. */
@Suppress("ModifierFactoryExtensionFunction")
internal fun RowScope.cell(): Modifier = Modifier.weight(1f).fillMaxHeight()

/** A small caption over a row of cards inside a step. */
@Composable
private fun RowTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One step of the studio: [content] stacked with even gaps. */
@Composable
private fun Step(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/**
 * The step [section] under the preview. [onColor] opens the colour editor for the accent or a colour of the
 * mode; the rest edits [look] at once.
 */
@Composable
internal fun SectionContent(
    section: StudioSection,
    look: StudioLook,
    settings: AppSettings,
    dark: Boolean,
    edit: LookEdit,
    onColor: (ColorFocus) -> Unit,
    onWizard: () -> Unit,
    onPoster: () -> Unit,
    onRandom: () -> Unit,
    onApply: (GalleryItem) -> Unit,
    onMode: (ThemeMode) -> Unit,
    onAmoled: (Boolean) -> Unit,
    onDarkHours: (Int, Int) -> Unit,
    onOpenTabs: () -> Unit,
    onSave: () -> Unit,
    onShareLook: (SavedLook) -> Unit,
    onDeleteLook: (SavedLook) -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onReset: () -> Unit,
    onResetAll: () -> Unit,
) {
    val theme = look.theme
    when (section) {
        StudioSection.READY -> ReadyStep(look, settings, dark, onWizard, onPoster, onRandom, onApply)
        StudioSection.ACCENT -> AccentStep(theme, dark, edit, onColor, onPoster)
        StudioSection.INTENSITY -> IntensityStep(theme, dark, settings.amoled, edit)
        StudioSection.COLORS -> ColorsStep(theme, dark, settings.amoled, edit, onColor)
        StudioSection.CORNERS -> CornersStep(theme, dark, settings.amoled, edit)
        StudioSection.GLASS -> GlassStep(theme, dark, settings.amoled, edit)
        StudioSection.FONT -> FontStep(theme, edit)
        StudioSection.SIZE -> SizeStep(theme, edit)
        StudioSection.EFFECTS -> EffectsStep(theme, edit)
        StudioSection.MOTION -> MotionStep(theme, edit)
        StudioSection.MODE -> ModeStep(theme, settings, onMode, onAmoled, onDarkHours)
        StudioSection.HOME -> HomeStep(look, edit)
        StudioSection.POSTERS -> PostersStep(look, edit)
        StudioSection.CAPTION -> CaptionStep(look, dark, settings.amoled, edit)
        StudioSection.GRID -> GridStep(look, edit)
        StudioSection.SPACING -> SpacingStep(look, edit)
        StudioSection.FILTERS -> FiltersStep(look, dark, settings.amoled, edit)
        StudioSection.BAR -> BarStep(look, settings, dark, edit, onOpenTabs)
        StudioSection.PAGE_HEADER, StudioSection.PAGE_TITLE, StudioSection.PAGE_ORDER,
        StudioSection.PAGE_EPISODES, StudioSection.PAGE_BUTTONS, StudioSection.PAGE_COVER,
        -> PageStepContent(section, look, dark, settings.amoled, edit)
        StudioSection.MINE -> MineStep(settings, onApply, onSave, onShareLook, onDeleteLook, onShare, onCopy, onPaste, onReset, onResetAll)
    }
}

// ─── Готовые ────────────────────────────────────────────────────────────────────────────────────

/** A theme of the gallery: a ready one or one of «Мои темы». */
internal data class GalleryItem(val theme: AppTheme, val look: SavedLook? = null) {
    val title: String get() = look?.name ?: theme.name
}

@Composable
private fun ReadyStep(
    look: StudioLook,
    settings: AppSettings,
    dark: Boolean,
    onWizard: () -> Unit,
    onPoster: () -> Unit,
    onRandom: () -> Unit,
    onApply: (GalleryItem) -> Unit,
) {
    val items = remember(settings.savedLooks) {
        ThemePresets.map { GalleryItem(it) } + settings.savedLooks.map { GalleryItem(it.theme, it) }
    }
    Step {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ActionChip("За 30 секунд", Icons.Rounded.AutoFixHigh, onWizard, Modifier.weight(1.2f), strong = true)
            ActionChip("Из картинки", Icons.Rounded.Image, onPoster, Modifier.weight(1f))
            ActionChip("Случайная", Icons.Rounded.Casino, onRandom, Modifier.weight(1f))
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { (if (it.look != null) "my:" else "ready:") + it.title }) { entry ->
                val r = remember(entry.theme, dark, settings.amoled) { resolveTheme(entry.theme, dark, settings.amoled) }
                val current = entry.theme.looksLike(look.theme)
                ThemeCard(entry, r, current) { if (!current) onApply(entry) }
            }
        }
    }
}

/** A theme of «Готовые»: a little phone in its colours, its name and what makes it special. */
@Composable
internal fun ThemeCard(entry: GalleryItem, r: ResolvedTheme, current: Boolean, width: Dp = 98.dp, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(corner(20))
    Column(
        Modifier
            .width(width)
            .clip(shape)
            .background(if (current) Hikari.colors.soft else Color.Transparent)
            .border(if (current) 2.dp else 0.dp, if (current) scheme.onSurface else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            MiniPhone(r, entry.theme, Modifier.fillMaxWidth())
            if (current) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, null, tint = scheme.surface, modifier = Modifier.size(14.dp)) }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            entry.title,
            style = MaterialTheme.typography.labelLarge,
            fontFamily = fontFamily(entry.theme.font),
            fontWeight = FontWeight.Bold,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ActionChip(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(if (strong) colors.cta else colors.accent.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (strong) colors.onCta else scheme.onSurface, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(5.dp))
        BasicText(
            text,
            style = MaterialTheme.typography.labelLarge.copy(color = if (strong) colors.onCta else scheme.onSurface, fontWeight = FontWeight.Bold),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize, stepSize = 0.5.sp),
        )
    }
}

/**
 * «Главная» on a little phone, drawn by hand with the colours of [r]: the title, «Продолжить», the filters, the
 * posters in the theme's corners and font, and the glass bar. Several themes can be on screen at once.
 */
@Composable
internal fun MiniPhone(r: ResolvedTheme, theme: AppTheme, modifier: Modifier = Modifier) {
    val k = theme.corners
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .aspectRatio(0.62f)
            .clip(shape)
            .background(r.scheme.background)
            .border(1.dp, r.scheme.outlineVariant, shape),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.width(30.dp).height(5.dp).clip(CircleShape).background(r.scheme.onBackground))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape((8 * k).dp))
                    .background(r.scheme.surfaceContainer)
                    .padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.fillMaxWidth(0.7f).height(3.dp).clip(CircleShape).background(r.scheme.onSurface.copy(alpha = 0.8f)))
                Box(Modifier.fillMaxWidth(0.45f).height(3.dp).clip(CircleShape).background(r.scheme.onSurfaceVariant.copy(alpha = 0.6f)))
                Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(r.scheme.surfaceContainerHighest)) {
                    Box(Modifier.fillMaxWidth(0.55f).fillMaxHeight().clip(CircleShape).background(r.colors.accent))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(2) {
                    Box(Modifier.weight(1f).aspectRatio(0.7f).clip(RoundedCornerShape((6 * k).dp)).background(r.scheme.surfaceContainerHigh))
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape((7 * k).dp))
                    .background(r.colors.cta),
            )
        }
    }
}

@Composable
private fun QuickTile(title: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Hikari.colors
    Row(
        modifier
            .clip(RoundedCornerShape(corner(16)))
            .background(colors.accent.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(colors.accent), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = colors.onAccent, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
    }
}

// ─── Цвет ───────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun AccentStep(theme: AppTheme, dark: Boolean, edit: LookEdit, onColor: (ColorFocus) -> Unit, onPoster: () -> Unit) {
    val tick = rememberTick()
    val all = remember { ClassicAccents + ExtraAccents }
    fun uses(a: AccentPair) = !theme.wallpaper && theme.accent == a.dark && theme.accentLight == a.light
    val own = !theme.wallpaper && all.none { uses(it) }
    val accent = Color(if (dark) theme.accent else theme.accentLight)
    val chosen = when {
        theme.wallpaper -> "Цвет из обоев"
        own -> "Свой цвет"
        else -> all.first { uses(it) }.name
    }
    Step {
        val cells = buildList<@Composable RowScope.() -> Unit> {
            add { AccentCell(accent, "Свой", own, cell(), rainbow = !own, icon = if (own) null else Icons.Rounded.Add) { onColor(ColorFocus.Accent) } }
            all.forEach { a ->
                add {
                    AccentCell(Color(if (dark) a.dark else a.light), a.name, uses(a), cell()) {
                        tick()
                        edit.themeOnly { it.copy(accent = a.dark, accentLight = a.light, wallpaper = false) }
                    }
                }
            }
            add { AccentCell(MaterialTheme.colorScheme.surfaceContainerHighest, "Постер", false, cell(), icon = Icons.Rounded.Image, onClick = onPoster) }
            if (Build.VERSION.SDK_INT >= 31) {
                add {
                    AccentCell(MaterialTheme.colorScheme.surfaceContainerHighest, "Обои", theme.wallpaper, cell(), icon = Icons.Rounded.Wallpaper) {
                        tick()
                        edit.themeOnly { it.copy(wallpaper = !it.wallpaper) }
                    }
                }
            }
        }
        cells.chunked(6).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { it() }
                repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Text(
            "Выбран: $chosen · ${accentHint(theme).replaceFirstChar { it.lowercase() }}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AccentCell(
    color: Color,
    label: String,
    selected: Boolean,
    modifier: Modifier,
    rainbow: Boolean = false,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth(0.82f)
                .aspectRatio(1f)
                .clip(CircleShape)
                .background(if (rainbow) Brush.sweepGradient(HUES) else SolidColor(color))
                .border(
                    if (selected) 3.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                    CircleShape,
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            when {
                icon != null -> Icon(icon, label, tint = if (rainbow) Color.White else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
                selected -> Icon(Icons.Rounded.Check, label, tint = color.readable(), modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(3.dp))
        BasicText(
            label,
            style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize, stepSize = 0.5.sp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun IntensityStep(theme: AppTheme, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val current = ThemeIntensity.of(theme)
    val exact = kotlin.math.abs(current.colorful - theme.colorful) < 0.03f && kotlin.math.abs(current.tint - theme.tint) < 0.03f
    Step {
        CardRow {
            ThemeIntensity.entries.forEach { i ->
                val t = theme.copy(colorful = i.colorful, tint = i.tint)
                val r = remember(t, dark, amoled) { resolveTheme(t, dark, amoled) }
                ChoiceCard(i.title, exact && i == current, {
                    tick()
                    edit.themeOnly { it.copy(colorful = i.colorful, tint = i.tint) }
                }, cell()) {
                    MiniScreen(r, t, Modifier.fillMaxWidth().height(52.dp))
                }
            }
        }
        RowTitle("Точнее — ведите пальцем")
        IntensityPad(
            theme.colorful,
            theme.tint,
            Color(if (dark) theme.accent else theme.accentLight),
            onChange = { c, t -> edit.themeOnly("pad") { it.copy(colorful = c, tint = t) } },
            height = 96.dp,
        )
    }
}

@Composable
private fun ColorsStep(theme: AppTheme, dark: Boolean, amoled: Boolean, edit: LookEdit, onColor: (ColorFocus) -> Unit) {
    val resolved = remember(theme, dark, amoled) { resolveTheme(theme, dark, amoled) }
    val custom = theme.colorsOf(dark)
    Step {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (dark) Icons.Rounded.DarkMode else Icons.Rounded.LightMode, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            RowTitle(if (dark) "Для тёмной темы · ☀ сверху — для светлой" else "Для светлой темы · ☾ сверху — для тёмной")
        }
        CardRow {
            ColorSlot.entries.forEach { slot ->
                val stored = custom.colorOf(slot)
                ChoiceCard(slot.title, false, { onColor(ColorFocus.Slot(slot)) }, cell(), subtitle = if (stored != null) "свой" else "как в теме") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .clip(RoundedCornerShape(corner(12)))
                            .background(slotColor(resolved, slot))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(corner(12))),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (slot) {
                            ColorSlot.TEXT -> Text("Аа", color = resolved.scheme.background, style = MaterialTheme.typography.titleMedium)
                            ColorSlot.CTA -> Text("Ок", color = resolved.colors.onCta, style = MaterialTheme.typography.labelLarge)
                            else -> Text("Аа", color = resolved.scheme.onSurface, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
        if (!custom.isEmpty) {
            ToolLink("Вернуть цвета темы", "Убрать свои цвета у ${if (dark) "тёмной" else "светлой"} темы", Icons.Rounded.RestartAlt) {
                edit.themeOnly { t -> t.withColors(dark, ThemeColors()) }
            }
        } else {
            Text(
                "Или нажмите прямо на фон, карточку или кнопку на макете",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The colour editor that takes the place of a step: a title with «Готово», then the picker. The preview above
 * changes under the finger.
 */
@Composable
internal fun ColorEditor(
    focus: ColorFocus,
    theme: AppTheme,
    dark: Boolean,
    amoled: Boolean,
    edit: LookEdit,
    onClose: () -> Unit,
) {
    val resolved = remember(theme, dark, amoled) { resolveTheme(theme, dark, amoled) }
    val mode = if (dark) "тёмная тема" else "светлая тема"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (focus) {
            ColorFocus.Accent -> {
                var both by remember { mutableStateOf(true) }
                EditorTitle("Свой акцент", if (both) "для обеих тем" else mode, null, onClose)
                CompactColorPicker(
                    color = Color(if (dark) theme.accent else theme.accentLight),
                    against = resolved.scheme.background,
                    minRatio = 3.0,
                    onChange = { c ->
                        val v = c.toArgb()
                        edit.themeOnly("accent") { t ->
                            if (both) {
                                // The other mode gets the same hue, made readable on its own background.
                                val (d, l) = ThemeGenerator.accentPair(v)
                                if (dark) t.copy(accent = v.argbLong(), accentLight = l, wallpaper = false)
                                else t.copy(accent = d, accentLight = v.argbLong(), wallpaper = false)
                            } else if (dark) {
                                t.copy(accent = v.argbLong(), wallpaper = false)
                            } else {
                                t.copy(accentLight = v.argbLong(), wallpaper = false)
                            }
                        }
                    },
                ) {
                    ToggleChip("Обе темы", both) { both = !both }
                }
            }
            is ColorFocus.Slot -> {
                val slot = focus.slot
                val stored = theme.colorsOf(dark).colorOf(slot)
                EditorTitle(
                    slot.title,
                    if (slot == ColorSlot.BACKGROUND && dark && amoled) "$mode · сейчас AMOLED" else mode,
                    if (stored == null) null else ({ edit.themeOnly { t -> t.withColors(dark, t.colorsOf(dark).with(slot, null)) } }),
                    onClose,
                )
                CompactColorPicker(
                    color = stored?.let { Color(it) } ?: slotColor(resolved, slot),
                    against = when (slot) {
                        ColorSlot.BACKGROUND -> resolved.scheme.onBackground
                        ColorSlot.SURFACE -> resolved.scheme.onSurface
                        else -> resolved.scheme.background
                    },
                    minRatio = if (slot == ColorSlot.CTA) 3.0 else 4.5,
                    // A button takes bright colours; backgrounds and text keep their lightness in other hues.
                    palette = if (slot == ColorSlot.CTA) PickerPalette.VIVID else PickerPalette.SHADES,
                    onChange = { c ->
                        edit.themeOnly("slot-${slot.name}-$dark") { t -> t.withColors(dark, t.colorsOf(dark).with(slot, c.toArgb().argbLong())) }
                    },
                )
            }
        }
    }
}

@Composable
private fun EditorTitle(title: String, subtitle: String, onReset: (() -> Unit)?, onClose: () -> Unit) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        if (onReset != null) {
            Text(
                "Как в теме",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurface,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(scheme.surfaceContainerHigh)
                    .clickable(onClick = onReset)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Box(
            Modifier
                .height(36.dp)
                .clip(CircleShape)
                .background(colors.cta)
                .clickable(onClick = onClose)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Готово", style = MaterialTheme.typography.labelLarge, color = colors.onCta, fontWeight = FontWeight.Bold)
        }
    }
}

// ─── Формы ──────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun CornersStep(theme: AppTheme, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(theme, dark, amoled) { resolveTheme(theme, dark, amoled) }
    val chosen = ThemeWords.nearest(ThemeWords.corners, theme.corners)
    Step {
        CardRow {
            ThemeWords.corners.forEachIndexed { i, step ->
                ChoiceCard(step.title, i == chosen, {
                    tick()
                    edit.themeOnly { it.copy(corners = step.value) }
                }, cell()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape((14 * step.value).dp))
                            .background(r.colors.cta),
                    )
                }
            }
        }
        RowTitle("Точнее")
        FineSlider(theme.corners, 0f..AppTheme.MAX_CORNERS, "Острее", "Круглее") { v -> edit.themeOnly("corners") { it.copy(corners = v) } }
    }
}

@Composable
private fun GlassStep(theme: AppTheme, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(theme, dark, amoled) { resolveTheme(theme, dark, amoled) }
    val chosen = ThemeWords.nearest(ThemeWords.glass, theme.glass)
    Step {
        CardRow {
            ThemeWords.glass.forEachIndexed { i, step ->
                ChoiceCard(step.title, i == chosen, {
                    tick()
                    edit.themeOnly { it.copy(glass = step.value) }
                }, cell()) {
                    GlassPicture(r, step.value, theme.glassBorder)
                }
            }
        }
        CardRow {
            listOf(true to "С контуром", false to "Без контура").forEach { (on, title) ->
                ChoiceCard(title, theme.glassBorder == on, {
                    tick()
                    edit.themeOnly { it.copy(glassBorder = on) }
                }, cell()) {
                    GlassPicture(r, theme.glass, on, Modifier.fillMaxWidth(0.7f))
                }
            }
        }
    }
}

/** A glass bar over a colourful poster: how see-through the bars are. */
@Composable
private fun GlassPicture(r: ResolvedTheme, glass: Float, border: Boolean, modifier: Modifier = Modifier) {
    val alpha = if (r.colors.isDark) glass else (glass + 0.03f).coerceAtMost(1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(corner(10)))
            .background(Brush.linearGradient(listOf(Color(0xFFE88AA0), Color(0xFF6A5ACD), Color(0xFF2EC4B6)))),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier
                .padding(5.dp)
                .fillMaxWidth()
                .height(17.dp)
                .clip(CircleShape)
                .background(r.colors.glass.copy(alpha = alpha))
                .then(if (border) Modifier.border(1.dp, r.colors.glassBorder.copy(alpha = 0.6f), CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { i ->
                    Box(Modifier.size(5.dp).clip(CircleShape).background(if (i == 0) r.colors.accent else r.scheme.onSurfaceVariant))
                }
            }
        }
    }
}

/** A slider for the exact value under the cards; the cards are the main way. */
@Composable
private fun FineSlider(value: Float, range: ClosedFloatingPointRange<Float>, start: String, end: String, onChange: (Float) -> Unit) {
    val colors = Hikari.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(start, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = value,
            onValueChange = { onChange((it * 20).toInt() / 20f) },
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = colors.cta,
                activeTrackColor = colors.cta,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Text(end, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ─── Текст ──────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun FontStep(theme: AppTheme, edit: LookEdit) {
    val tick = rememberTick()
    val scheme = MaterialTheme.colorScheme
    Step {
        CardRow {
            ThemeFont.entries.forEach { font ->
                ChoiceCard(font.title, theme.font == font, {
                    tick()
                    edit.themeOnly { it.copy(font = font) }
                }, cell()) {
                    Text("Аа", fontFamily = fontFamily(font), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
                }
            }
        }
        RowTitle("Насыщенность")
        val chosen = ThemeWords.nearestInt(ThemeWords.weight, theme.weight)
        CardRow {
            ThemeWords.weight.forEachIndexed { i, step ->
                ChoiceCard(step.title, i == chosen, {
                    tick()
                    edit.themeOnly { it.copy(weight = step.value) }
                }, cell()) {
                    Text(
                        "Аа",
                        fontFamily = fontFamily(theme.font),
                        fontWeight = FontWeight((500 + step.value).coerceIn(100, 900)),
                        fontSize = 20.sp,
                        color = scheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun SizeStep(theme: AppTheme, edit: LookEdit) {
    val tick = rememberTick()
    val scheme = MaterialTheme.colorScheme
    Step {
        RowTitle("Текст")
        val text = ThemeWords.nearest(ThemeWords.textScale, theme.textScale)
        CardRow {
            ThemeWords.textScale.forEachIndexed { i, step ->
                ChoiceCard(step.title, i == text, {
                    tick()
                    edit.themeOnly { it.copy(textScale = step.value) }
                }, cell()) {
                    Text("А", fontFamily = fontFamily(theme.font), fontSize = (18 * step.value).sp, color = scheme.onSurface)
                }
            }
        }
        RowTitle("Весь интерфейс")
        val ui = ThemeWords.nearest(ThemeWords.uiScale, theme.uiScale)
        CardRow {
            ThemeWords.uiScale.forEachIndexed { i, step ->
                ChoiceCard(step.title, i == ui, {
                    tick()
                    edit.themeOnly { it.copy(uiScale = step.value) }
                }, cell()) {
                    ScalePicture(step.value)
                }
            }
        }
    }
}

/** Three rows of «poster and lines» — fewer and bigger as the interface grows. */
@Composable
private fun ScalePicture(scale: Float) {
    val scheme = MaterialTheme.colorScheme
    val accent = Hikari.colors.accent
    Column(
        Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy((2 * scale).dp),
    ) {
        repeat(3) { i ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size((9 * scale).dp).clip(RoundedCornerShape(2.dp)).background(if (i == 0) accent else scheme.outline))
                Spacer(Modifier.width((4 * scale).dp))
                Box(Modifier.fillMaxWidth(0.8f).height((3 * scale).dp).clip(CircleShape).background(scheme.outline))
            }
        }
    }
}

// ─── Эффекты и анимации ─────────────────────────────────────────────────────────────────────────

@Composable
private fun EffectsStep(theme: AppTheme, edit: LookEdit) {
    val tick = rememberTick()
    val month = remember { Calendar.getInstance().get(Calendar.MONTH) + 1 }
    Step {
        SeasonEffect.entries.chunked(3).forEach { row ->
            CardRow {
                row.forEach { effect ->
                    ChoiceCard(
                        if (effect == SeasonEffect.AUTO) "По сезону · ${SeasonEffect.AUTO.resolve(month)?.title?.lowercase()}" else effect.title,
                        theme.effect == effect,
                        {
                            tick()
                            edit.themeOnly { it.copy(effect = effect) }
                        },
                        cell(),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .clip(RoundedCornerShape(corner(12)))
                                .background(
                                    Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.background)),
                                ),
                        ) {
                            if (effect == SeasonEffect.OFF) {
                                Text("—", modifier = Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                SeasonEffects(effect, Modifier.fillMaxSize(), animate = theme.motion != Motion.OFF)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MotionStep(theme: AppTheme, edit: LookEdit) {
    val tick = rememberTick()
    Step {
        CardRow {
            Motion.entries.forEach { m ->
                ChoiceCard(m.title, theme.motion == m, {
                    tick()
                    edit.themeOnly { it.copy(motion = m) }
                }, cell()) {
                    MotionPicture(m)
                }
            }
        }
        Text(
            "Без анимации эффекты замирают, а экраны сменяются сразу",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A dot running at the speed of the transitions (or standing still). */
@Composable
private fun MotionPicture(motion: Motion) {
    val accent = Hikari.colors.accent
    val transition = rememberInfiniteTransition(label = "motion")
    val duration = if (motion == Motion.FAST) 520 else 1100
    val x by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(duration, easing = LinearEasing), RepeatMode.Reverse), label = "dot")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(Modifier.fillMaxWidth().height(36.dp)) {
        val r = size.height / 2
        drawRoundRect(track, cornerRadius = CornerRadius(r, r))
        val travel = size.width - 2 * r
        val cx = r + if (motion == Motion.OFF) travel / 2 else travel * x
        drawCircle(accent, radius = r - 6.dp.toPx(), center = Offset(cx, r))
    }
}

// ─── Режим ──────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun ModeStep(
    theme: AppTheme,
    settings: AppSettings,
    onMode: (ThemeMode) -> Unit,
    onAmoled: (Boolean) -> Unit,
    onDarkHours: (Int, Int) -> Unit,
) {
    val tick = rememberTick()
    Step {
        CardRow {
            ThemeMode.entries.forEach { mode ->
                ChoiceCard(mode.title, settings.themeMode == mode, {
                    tick()
                    onMode(mode)
                }, cell()) {
                    ModePicture(theme, mode, settings.amoled)
                }
            }
        }
        if (settings.themeMode == ThemeMode.SCHEDULE) {
            DarkHoursRows(settings.darkFromHour, settings.darkToHour, onDarkHours)
        }
        RowTitle("Тёмный фон")
        CardRow {
            listOf(false to "Графит", true to "Чёрный AMOLED").forEach { (black, title) ->
                ChoiceCard(title, settings.amoled == black, {
                    tick()
                    onAmoled(black)
                }, cell()) {
                    val r = remember(theme, black) { resolveTheme(theme, true, black) }
                    MiniScreen(r, theme, Modifier.fillMaxWidth().height(40.dp))
                }
            }
        }
    }
}

@Composable
private fun ModePicture(theme: AppTheme, mode: ThemeMode, amoled: Boolean) {
    val darkR = remember(theme, amoled) { resolveTheme(theme, true, amoled) }
    val lightR = remember(theme) { resolveTheme(theme, false, false) }
    val m = Modifier.fillMaxWidth().height(52.dp)
    when (mode) {
        ThemeMode.DARK -> MiniScreen(darkR, theme, m, Icons.Rounded.DarkMode)
        ThemeMode.LIGHT -> MiniScreen(lightR, theme, m, Icons.Rounded.LightMode)
        ThemeMode.SYSTEM -> Row(m.clip(RoundedCornerShape(corner(10)))) {
            MiniScreen(lightR, theme, Modifier.weight(1f).fillMaxHeight(), rounded = false)
            MiniScreen(darkR, theme, Modifier.weight(1f).fillMaxHeight(), rounded = false)
        }
        ThemeMode.SCHEDULE -> Box(m) {
            Row(Modifier.fillMaxSize().clip(RoundedCornerShape(corner(10)))) {
                MiniScreen(lightR, theme, Modifier.weight(1f).fillMaxHeight(), rounded = false)
                MiniScreen(darkR, theme, Modifier.weight(1f).fillMaxHeight(), rounded = false)
            }
            Icon(Icons.Rounded.Schedule, null, tint = darkR.scheme.onBackground, modifier = Modifier.align(Alignment.Center).size(20.dp))
        }
    }
}

// ─── Раскладка ──────────────────────────────────────────────────────────────────────────────────

@Composable
private fun HomeStep(look: StudioLook, edit: LookEdit) {
    val tick = rememberTick()
    val shown = look.home
    Step {
        CardRow {
            HomeSection.entries.forEach { section ->
                val on = section in shown
                val place = shown.indexOf(section)
                ChoiceCard(
                    section.title,
                    on,
                    {
                        tick()
                        edit(null) { l -> l.copy(home = if (on) l.home - section else l.home + section) }
                    },
                    cell(),
                    subtitle = if (on) "${place + 1}-й ряд" else "скрыт",
                ) {
                    HomeRowPicture(section, on)
                }
            }
        }
        if (shown.size > 1) {
            ToolLink("Поменять ряды местами", shown.joinToString(" → ") { it.title }, Icons.Rounded.SwapVert) {
                tick()
                edit(null) { l -> l.copy(home = l.home.reversed()) }
            }
        } else {
            Text(
                "Нажмите на ряд, чтобы показать или скрыть его",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HomeRowPicture(section: HomeSection, on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val colors = Hikari.colors
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (on) 1f else 0.4f)
            .clip(RoundedCornerShape(corner(10)))
            .background(scheme.background)
            .padding(6.dp),
    ) {
        when (section) {
            HomeSection.CONTINUE -> Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(2) { i ->
                    Box(
                        Modifier
                            .weight(if (i == 0) 1f else 0.4f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(corner(6)))
                            .background(Brush.linearGradient(listOf(Color.hsv(200f + i * 60, 0.4f, 0.8f), Color.hsv(240f + i * 60, 0.6f, 0.35f)))),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        Box(Modifier.padding(4.dp).fillMaxWidth(0.5f).height(3.dp).clip(CircleShape).background(colors.accent))
                    }
                }
            }
            HomeSection.LISTING -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(3) { i ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(16.dp)
                            .clip(CircleShape)
                            .background(if (i == 0) colors.cta else scheme.surfaceContainerHighest),
                    )
                }
            }
        }
    }
}

private val RADIUS_CHOICES = listOf<Pair<Int?, String>>(null to "Как в теме", 0 to "Прямые", 8 to "Мягкие", 16 to "Круглые", 26 to "Овальные")

/** A poster of the steps: its shape, its corners and a soft moon on it. */
@Composable
private fun PosterShape(ratio: Float, radius: Dp, height: Dp = 46.dp, hue: Float = 290f) {
    Box(
        Modifier
            .height(height)
            .aspectRatio(1f / ratio)
            .clip(RoundedCornerShape(radius))
            .background(Brush.linearGradient(listOf(Color.hsv(hue, 0.42f, 0.8f), Color.hsv((hue + 40f) % 360f, 0.62f, 0.3f)))),
    )
}

@Composable
private fun PostersStep(look: StudioLook, edit: LookEdit) {
    val tick = rememberTick()
    val grid = look.grid
    val themeRadius = (14 * look.theme.corners).dp
    Step {
        RowTitle("Форма")
        CardRow {
            GridLook.SHAPES.forEach { (ratio, name) ->
                ChoiceCard(name, kotlin.math.abs(grid.ratio - ratio) < 0.01f, {
                    tick()
                    edit(null) { l -> l.copy(grid = l.grid.copy(ratio = ratio)) }
                }, cell()) {
                    Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
                        PosterShape(ratio, (grid.radius?.dp ?: themeRadius) * 0.45f)
                    }
                }
            }
        }
        RowTitle("Углы постера")
        CardRow {
            RADIUS_CHOICES.forEach { (radius, title) ->
                ChoiceCard(title, grid.radius == radius, {
                    tick()
                    edit(null) { l -> l.copy(grid = l.grid.copy(radius = radius)) }
                }, cell()) {
                    Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
                        PosterShape(grid.ratio, ((radius ?: (14 * look.theme.corners).toInt()) * 0.55f).dp, hue = 200f)
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptionStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val grid = look.grid
    val r = remember(look.theme, dark, amoled) { resolveTheme(look.theme, dark, amoled) }
    Step {
        CardRow {
            PosterCaption.entries.forEach { caption ->
                ChoiceCard(caption.title, grid.caption == caption, {
                    tick()
                    edit(null) { l -> l.copy(grid = l.grid.copy(caption = caption)) }
                }, cell()) {
                    CaptionPicture(caption, r)
                }
            }
        }
        if (grid.caption != PosterCaption.NONE) {
            RowTitle("Строк названия")
            CardRow {
                (1..GridLook.MAX_LINES).forEach { n ->
                    ChoiceCard(
                        when (n) {
                            1 -> "Одна"
                            2 -> "Две"
                            else -> "Три"
                        },
                        grid.titleLines == n,
                        {
                            tick()
                            edit(null) { l -> l.copy(grid = l.grid.copy(titleLines = n)) }
                        },
                        cell(),
                    ) {
                        Column(Modifier.fillMaxWidth().height(26.dp), verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                            repeat(n) { i ->
                                Box(Modifier.fillMaxWidth(if (i == n - 1) 0.6f else 0.9f).height(4.dp).clip(CircleShape).background(r.scheme.onSurface))
                            }
                        }
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("★ Оценка на постере", look.posterScore) {
                tick()
                edit(null) { l -> l.copy(posterScore = !l.posterScore) }
            }
            ToggleChip("Год и серии", look.posterSubtitle) {
                tick()
                edit(null) { l -> l.copy(posterSubtitle = !l.posterSubtitle) }
            }
        }
    }
}

@Composable
private fun CaptionPicture(caption: PosterCaption, r: ResolvedTheme) {
    Row(Modifier.height(46.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(2) { i ->
            Column(Modifier.width(26.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(corner(4)))
                        .background(Brush.linearGradient(listOf(Color.hsv(200f + i * 70, 0.42f, 0.8f), Color.hsv(240f + i * 70, 0.62f, 0.3f)))),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    if (caption == PosterCaption.OVER) {
                        Box(Modifier.padding(3.dp).fillMaxWidth(0.8f).height(3.dp).clip(CircleShape).background(Color.White))
                    }
                }
                if (caption == PosterCaption.BELOW) {
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.fillMaxWidth(0.9f).height(3.dp).clip(CircleShape).background(r.scheme.onBackground))
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.fillMaxWidth(0.6f).height(3.dp).clip(CircleShape).background(r.scheme.onSurfaceVariant))
                }
            }
        }
    }
}

@Composable
private fun ToggleChip(text: String, on: Boolean, onClick: () -> Unit) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(if (on) colors.cta else scheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (on) {
            Icon(Icons.Rounded.Check, null, tint = colors.onCta, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) colors.onCta else scheme.onSurface, maxLines = 1)
    }
}

private val COLUMN_CHOICES = listOf(0 to "Авто", 2 to "2", 3 to "3", 4 to "4", 5 to "5", 6 to "6")
private val SHELF_CHOICES = listOf(0.85f to "Мельче", 1f to "Обычные", 1.25f to "Крупнее")

@Composable
private fun GridStep(look: StudioLook, edit: LookEdit) {
    val tick = rememberTick()
    val grid = look.grid
    Step {
        RowTitle("Постеров в ряду")
        CardRow {
            COLUMN_CHOICES.forEach { (n, title) ->
                ChoiceCard(title, grid.columns == n, {
                    tick()
                    edit(null) { l -> l.copy(grid = l.grid.copy(columns = n)) }
                }, cell()) {
                    ColumnsPicture(if (n == 0) 3 else n)
                }
            }
        }
        RowTitle("Плотность")
        val density = GridDensity.of(grid)
        val exact = density.gapX == grid.gapX && density.gapY == grid.gapY && density.edge == grid.edge
        CardRow {
            GridDensity.entries.forEach { d ->
                ChoiceCard(d.title, exact && d == density, {
                    tick()
                    edit(null) { l -> l.copy(grid = d.applyTo(l.grid)) }
                }, cell()) {
                    ColumnsPicture(3, gap = d.gapX / 3f)
                }
            }
        }
        RowTitle("Полки «Продолжить» и подборок")
        CardRow {
            SHELF_CHOICES.forEach { (v, title) ->
                ChoiceCard(title, kotlin.math.abs(grid.shelf - v) < 0.05f, {
                    tick()
                    edit(null) { l -> l.copy(grid = l.grid.copy(shelf = v)) }
                }, cell()) {
                    Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .width((44 * v).dp)
                                .height((26 * v).dp)
                                .clip(RoundedCornerShape(corner(6)))
                                .background(Brush.linearGradient(listOf(Color.hsv(200f, 0.4f, 0.8f), Color.hsv(240f, 0.6f, 0.35f)))),
                        )
                    }
                }
            }
        }
    }
}

/** What a fine control of «Отступы» changes, drawn: two posters and the gap between them. */
private enum class Gap { BETWEEN, ROWS, EDGE }

@Composable
private fun SpacingStep(look: StudioLook, edit: LookEdit) {
    val grid = look.grid
    Step {
        SpacingRow(Gap.BETWEEN, "Между постерами", grid.gapX, GridLook.MAX_GAP) { v -> edit("gapX") { l -> l.copy(grid = l.grid.copy(gapX = v)) } }
        SpacingRow(Gap.ROWS, "Между рядами", grid.gapY, GridLook.MAX_GAP) { v -> edit("gapY") { l -> l.copy(grid = l.grid.copy(gapY = v)) } }
        SpacingRow(Gap.EDGE, "От краёв экрана", grid.edge, GridLook.MAX_EDGE) { v -> edit("edge") { l -> l.copy(grid = l.grid.copy(edge = v)) } }
        val d = GridDensity.of(grid)
        Text(
            if (d.gapX == grid.gapX && d.gapY == grid.gapY && d.edge == grid.edge) "Сейчас: «${d.title.lowercase()}»" else "Свои отступы · ближе всего к «${d.title.lowercase()}»",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A fine control: a picture of what it changes, its name and value, −/+ and a slider between them. */
@Composable
private fun SpacingRow(kind: Gap, title: String, value: Int, max: Int, onChange: (Int) -> Unit) {
    val tick = rememberTick()
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    fun set(v: Int) {
        val next = v.coerceIn(0, max)
        if (next != value) {
            if (next % 4 == 0) tick()
            onChange(next)
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(16)))
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GapPicture(kind, value)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.width(78.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = scheme.onSurface, maxLines = 2, lineHeight = 14.sp)
            Text("$value dp", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
        StepButton("−", value > 0) { set(value - 1) }
        Slider(
            value = value.toFloat(),
            onValueChange = { set(it.roundToInt()) },
            valueRange = 0f..max.toFloat(),
            colors = SliderDefaults.colors(thumbColor = colors.cta, activeTrackColor = colors.cta, inactiveTrackColor = scheme.surfaceContainerHighest),
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
        )
        StepButton("+", value < max) { set(value + 1) }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.35f),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface) }
}

@Composable
private fun GapPicture(kind: Gap, value: Int) {
    val accent = Hikari.colors.accent
    val gap = (2 + value / 4f).dp
    Box(
        Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(corner(8)))
            .background(MaterialTheme.colorScheme.background)
            .padding(if (kind == Gap.EDGE) gap.coerceAtMost(12.dp) else 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        val poster = Modifier.clip(RoundedCornerShape(3.dp)).background(Brush.linearGradient(listOf(Color.hsv(290f, 0.42f, 0.8f), Color.hsv(330f, 0.62f, 0.35f))))
        when (kind) {
            Gap.BETWEEN -> Row(horizontalArrangement = Arrangement.spacedBy(gap.coerceAtMost(14.dp))) {
                repeat(2) { Box(poster.width(10.dp).height(22.dp)) }
            }
            Gap.ROWS -> Column(verticalArrangement = Arrangement.spacedBy(gap.coerceAtMost(14.dp))) {
                repeat(2) { Box(poster.width(18.dp).height(10.dp)) }
            }
            Gap.EDGE -> Box(Modifier.fillMaxSize().border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(2.dp)).padding(2.dp)) {
                Box(poster.fillMaxSize())
            }
        }
    }
}

@Composable
private fun ColumnsPicture(columns: Int, gap: Float = 2f) {
    Row(Modifier.fillMaxWidth().height(30.dp).padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
        repeat(columns) { i ->
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(corner(3)))
                    .background(Color.hsv((i * 47f + 200f) % 360f, 0.45f, 0.75f)),
            )
        }
    }
}

@Composable
private fun FiltersStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(look.theme, dark, amoled) { resolveTheme(look.theme, dark, amoled) }
    Step {
        CardRow {
            FilterPlacement.entries.forEach { p ->
                ChoiceCard(p.title, look.filters == p, {
                    tick()
                    edit(null) { it.copy(filters = p) }
                }, cell()) {
                    FiltersPicture(r, p)
                }
            }
        }
        Text(look.filters.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** «Главная» in a nutshell with the filter button where [placement] puts it. */
@Composable
private fun FiltersPicture(r: ResolvedTheme, placement: FilterPlacement) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(78.dp)
            .clip(RoundedCornerShape(corner(10)))
            .background(r.scheme.background)
            .padding(5.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (placement == FilterPlacement.TOP) FilterDot(r, 9.dp) else Spacer(Modifier.size(9.dp))
                Spacer(Modifier.weight(1f))
                Box(Modifier.width(26.dp).height(3.dp).clip(CircleShape).background(r.scheme.onBackground))
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(9.dp).clip(CircleShape).background(r.scheme.surfaceContainerHighest))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                if (placement != FilterPlacement.TOP) {
                    Box(Modifier.width(14.dp).height(7.dp).clip(CircleShape).background(r.colors.accent.copy(alpha = if (placement == FilterPlacement.ROW) 1f else 0.35f)))
                }
                Box(Modifier.width(16.dp).height(7.dp).clip(CircleShape).background(r.colors.cta))
                Box(Modifier.width(12.dp).height(7.dp).clip(CircleShape).background(r.scheme.surfaceContainerHigh))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(3) { Box(Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(3.dp)).background(r.scheme.surfaceContainerHigh)) }
            }
        }
        if (placement == FilterPlacement.FLOATING) {
            Box(Modifier.align(Alignment.BottomEnd).padding(2.dp).shadow(4.dp, CircleShape)) { FilterDot(r, 16.dp) }
        }
    }
}

@Composable
private fun FilterDot(r: ResolvedTheme, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(r.colors.accent), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Tune, null, tint = r.colors.onAccent, modifier = Modifier.size(size * 0.65f))
    }
}

@Composable
private fun BarStep(look: StudioLook, settings: AppSettings, dark: Boolean, edit: LookEdit, onOpenTabs: () -> Unit) {
    val tick = rememberTick()
    val r = remember(look.theme, dark, settings.amoled) { resolveTheme(look.theme, dark, settings.amoled) }
    Step {
        CardRow {
            NavBarStyle.entries.forEach { style ->
                ChoiceCard(style.title, look.navStyle == style, {
                    tick()
                    edit(null) { l -> l.copy(navStyle = style) }
                }, cell()) {
                    BarPicture(r, style, look.navLabels)
                }
            }
        }
        RowTitle("Подписи вкладок")
        CardRow {
            NavLabels.entries.forEach { labels ->
                ChoiceCard(labels.title, look.navLabels == labels, {
                    tick()
                    edit(null) { l -> l.copy(navLabels = labels) }
                }, cell()) {
                    BarPicture(r, look.navStyle, labels, small = true)
                }
            }
        }
        ToolLink("Какие вкладки", settings.tabs.joinToString(" · ") { it.title }, Icons.Rounded.SettingsSuggest, onOpenTabs)
    }
}

@Composable
private fun BarPicture(r: ResolvedTheme, style: NavBarStyle, labels: NavLabels, small: Boolean = false) {
    val floating = style == NavBarStyle.FLOATING
    val h = if (small) 40.dp else 56.dp
    Box(
        Modifier
            .fillMaxWidth()
            .height(h)
            .clip(RoundedCornerShape(corner(10)))
            .background(Brush.linearGradient(listOf(Color(0xFFE88AA0), Color(0xFF6A5ACD), Color(0xFF2EC4B6)))),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val barShape = if (floating) CircleShape else RoundedCornerShape(0.dp)
        Row(
            Modifier
                // Floating: lifted off the bottom and the sides, with a shadow — it hovers over the posters.
                .then(if (floating) Modifier.padding(start = 8.dp, end = 8.dp, bottom = if (small) 5.dp else 8.dp).shadow(6.dp, barShape) else Modifier)
                .fillMaxWidth()
                .height(if (small) 22.dp else 26.dp)
                .clip(barShape)
                .background(r.colors.glass.copy(alpha = if (floating) r.colors.glass.alpha else 1f))
                .then(
                    if (floating) Modifier.border(1.dp, r.colors.glassBorder.copy(alpha = 0.8f), barShape)
                    else Modifier.drawBehind { drawLine(r.scheme.outlineVariant, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) },
                )
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(4) { i ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(if (i == 0) r.colors.accent else r.scheme.onSurfaceVariant))
                    val label = labels == NavLabels.ALWAYS || (labels == NavLabels.SELECTED && i == 0)
                    if (label) {
                        Spacer(Modifier.height(2.dp))
                        Box(Modifier.width(10.dp).height(2.dp).clip(CircleShape).background(r.scheme.onSurfaceVariant))
                    }
                }
            }
        }
    }
}

// ─── Страница аниме ─────────────────────────────────────────────────────────────────────────────

/** A change of «Страница аниме» only. */
private fun LookEdit.page(block: (DetailsLook) -> DetailsLook) = this(null) { it.copy(details = block(it.details)) }

/** The anime page in a nutshell: [header] on top, then a button, lines of text and [body]. */
@Composable
private fun PagePicture(r: ResolvedTheme, header: DetailsHeader = DetailsHeader.BANNER, height: Dp = 64.dp, body: @Composable () -> Unit = {}) {
    val cover = Brush.linearGradient(listOf(Color.hsv(294f, 0.42f, 0.8f), Color.hsv(334f, 0.62f, 0.3f)))
    val back = Brush.linearGradient(listOf(Color.hsv(120f, 0.35f, 0.7f), Color.hsv(150f, 0.5f, 0.3f)))
    Column(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(corner(10)))
            .background(r.scheme.background),
    ) {
        when (header) {
            DetailsHeader.BANNER, DetailsHeader.SHARP -> Box(Modifier.fillMaxWidth().height(height * 0.45f).background(back)) {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to r.scheme.background.copy(alpha = if (header == DetailsHeader.BANNER) 0.55f else 0.05f),
                            1f to r.scheme.background,
                        ),
                    ),
                )
                Row(Modifier.align(Alignment.BottomStart).padding(start = 5.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.width(12.dp).aspectRatio(0.67f).clip(RoundedCornerShape(2.dp)).background(cover))
                    Spacer(Modifier.width(3.dp))
                    Box(Modifier.width(22.dp).height(3.dp).clip(CircleShape).background(r.scheme.onBackground))
                }
            }
            DetailsHeader.CENTER -> Box(Modifier.fillMaxWidth().height(height * 0.5f).background(back)) {
                Box(Modifier.fillMaxSize().background(r.scheme.background.copy(alpha = 0.7f)))
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.width(14.dp).aspectRatio(0.67f).clip(RoundedCornerShape(2.dp)).background(cover))
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.width(22.dp).height(3.dp).clip(CircleShape).background(r.scheme.onBackground))
                }
            }
            DetailsHeader.PLAIN -> Row(Modifier.padding(5.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.width(12.dp).aspectRatio(0.67f).clip(RoundedCornerShape(2.dp)).background(cover))
                Spacer(Modifier.width(3.dp))
                Box(Modifier.width(22.dp).height(3.dp).clip(CircleShape).background(r.scheme.onBackground))
            }
        }
        Column(Modifier.padding(horizontal = 5.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(CircleShape).background(r.colors.cta))
            body()
        }
    }
}

/** A step of «Страница аниме»: in the studio and in the sheet «Настроить страницу» of the page itself. */
@Composable
internal fun PageStepContent(section: StudioSection, look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    when (section) {
        StudioSection.PAGE_HEADER -> PageHeaderStep(look, dark, amoled, edit)
        StudioSection.PAGE_TITLE -> PageTitleStep(look, edit)
        StudioSection.PAGE_ORDER -> PageOrderStep(look, dark, amoled, edit)
        StudioSection.PAGE_EPISODES -> PageEpisodesStep(look, dark, amoled, edit)
        StudioSection.PAGE_BUTTONS -> PageButtonsStep(look, dark, amoled, edit)
        StudioSection.PAGE_COVER -> PageCoverStep(look, dark, amoled, edit)
        else -> Unit
    }
}

/** One of a few small choices in a row: the chosen one filled. */
@Composable
private fun <T> SmallChoices(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    val tick = rememberTick()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, title) ->
            Pill(title, value == selected, {
                tick()
                onPick(value)
            })
        }
    }
}

@Composable
private fun PageHeaderStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(look.theme, dark, amoled) { resolveTheme(look.theme, dark, amoled) }
    val d = look.details
    Step {
        CardRow {
            DetailsHeader.entries.forEach { h ->
                ChoiceCard(h.title, d.header == h, {
                    tick()
                    edit.page { it.copy(header = h) }
                }, cell()) {
                    PagePicture(r, h, height = 70.dp)
                }
            }
        }
        if (d.header != DetailsHeader.PLAIN) {
            RowTitle("Баннер")
            SmallChoices(DetailsLook.BANNER_DIMS.map { it.value to it.title }, DetailsLook.BANNER_DIMS.minBy { kotlin.math.abs(it.value - d.bannerDim) }.value) { v ->
                edit.page { it.copy(bannerDim = v) }
            }
        }
    }
}

@Composable
private fun PageTitleStep(look: StudioLook, edit: LookEdit) {
    val tick = rememberTick()
    val d = look.details
    val scheme = MaterialTheme.colorScheme
    Step {
        RowTitle("Постер")
        val poster = DetailsLook.POSTER_SIZES.minBy { kotlin.math.abs(it.value - d.posterScale) }.value
        CardRow {
            DetailsLook.POSTER_SIZES.forEach { step ->
                ChoiceCard(step.title, step.value == poster, {
                    tick()
                    edit.page { it.copy(posterScale = step.value) }
                }, cell()) {
                    Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
                        PosterShape(1.5f, corner(5), height = (34 * step.value).dp)
                    }
                }
            }
        }
        RowTitle("Название")
        val title = DetailsLook.TITLE_SIZES.minBy { kotlin.math.abs(it.value - d.titleScale) }.value
        CardRow {
            DetailsLook.TITLE_SIZES.forEach { step ->
                ChoiceCard(step.title, step.value == title, {
                    tick()
                    edit.page { it.copy(titleScale = step.value) }
                }, cell()) {
                    val base = MaterialTheme.typography.headlineSmall
                    Text("Аа", style = base.copy(fontSize = base.fontSize * step.value), color = scheme.onSurface)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("Оценка, тип и серии под названием", d.headerChips) {
                tick()
                edit.page { it.copy(headerChips = !it.headerChips) }
            }
        }
    }
}

@Composable
private fun PageOrderStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(look.theme, dark, amoled) { resolveTheme(look.theme, dark, amoled) }
    val d = look.details
    Step {
        CardRow {
            DetailsOrder.entries.forEach { o ->
                ChoiceCard(o.title, d.order == o, {
                    tick()
                    edit.page { it.copy(order = o) }
                }, cell()) {
                    PagePicture(r, d.header, height = 54.dp) {
                        val text: @Composable () -> Unit = {
                            repeat(2) { Box(Modifier.fillMaxWidth(0.9f).height(2.dp).clip(CircleShape).background(r.scheme.onSurfaceVariant)) }
                        }
                        val episodes: @Composable () -> Unit = {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                repeat(5) { i -> Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(if (i == 0) r.colors.accent else r.scheme.surfaceContainerHighest)) }
                            }
                        }
                        if (o == DetailsOrder.INFO_FIRST) {
                            text()
                            episodes()
                        } else {
                            episodes()
                            text()
                        }
                    }
                }
            }
        }
        RowTitle("Длина описания")
        SmallChoices(DetailsLook.DESCRIPTION_CHOICES, d.descriptionLines) { v -> edit.page { it.copy(descriptionLines = v) } }
        RowTitle("Студия")
        SmallChoices(StudioPlace.entries.map { it to it.title }, d.studio) { v -> edit.page { it.copy(studio = v) } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("Жанры", d.genres) {
                tick()
                edit.page { it.copy(genres = !it.genres) }
            }
            ToggleChip("Оценки сайтов", d.scores) {
                tick()
                edit.page { it.copy(scores = !it.scores) }
            }
            ToggleChip("Связанные", d.related) {
                tick()
                edit.page { it.copy(related = !it.related) }
            }
            ToggleChip("Похожие", d.similar) {
                tick()
                edit.page { it.copy(similar = !it.similar) }
            }
        }
        if (d.related || d.similar) {
            RowTitle(if (d.related && d.similar) "Карточки «Связанных» и «Похожих»" else if (d.related) "Карточки «Связанных»" else "Карточки «Похожих»")
            SmallChoices(RelatedCards.entries.map { it to it.title }, d.relatedCards) { v -> edit.page { it.copy(relatedCards = v) } }
        }
    }
}

@Composable
private fun PageEpisodesStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(look.theme, dark, amoled) { resolveTheme(look.theme, dark, amoled) }
    Step {
        CardRow {
            EpisodeStyle.entries.forEach { e ->
                ChoiceCard(e.title, look.details.episodes == e, {
                    tick()
                    edit.page { it.copy(episodes = e) }
                }, cell()) {
                    EpisodesPicture(r, e)
                }
            }
        }
        Text(
            when (look.details.episodes) {
                EpisodeStyle.ROWS -> "Номер или кадр, название и дата — как раньше"
                EpisodeStyle.COMPACT -> "Тонкие строки: много серий на экране"
                EpisodeStyle.GRID -> "Только номера плиткой — удобно для длинных сериалов"
                EpisodeStyle.CARDS -> "Крупные карточки с кадром по две в ряд"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val d = look.details
        if (d.episodes == EpisodeStyle.GRID) {
            RowTitle("Номеров в ряду")
            SmallChoices((DetailsLook.MIN_TILES..DetailsLook.MAX_TILES).map { it to "$it" }, d.tileColumns) { v -> edit.page { it.copy(tileColumns = v) } }
        }
        if (d.episodes != EpisodeStyle.GRID) {
            RowTitle("Названия серий")
            SmallChoices(EpisodeNames.entries.map { it to it.title }, d.episodeNames) { v -> edit.page { it.copy(episodeNames = v) } }
            Text(d.episodeNames.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d.episodes == EpisodeStyle.ROWS || d.episodes == EpisodeStyle.CARDS) {
                ToggleChip("Кадры серий", d.episodeThumbs) {
                    tick()
                    edit.page { it.copy(episodeThumbs = !it.episodeThumbs) }
                }
            }
            if (d.episodes == EpisodeStyle.ROWS) {
                ToggleChip("Дата и озвучка", d.episodeMeta) {
                    tick()
                    edit.page { it.copy(episodeMeta = !it.episodeMeta) }
                }
            }
            ToggleChip("Тусклые просмотренные", d.dimSeen) {
                tick()
                edit.page { it.copy(dimSeen = !it.dimSeen) }
            }
        }
    }
}

@Composable
private fun PageButtonsStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val r = remember(look.theme, dark, amoled) { resolveTheme(look.theme, dark, amoled) }
    val d = look.details
    Step {
        CardRow {
            ActionsPlace.entries.forEach { p ->
                ChoiceCard(p.title, d.actions == p, {
                    tick()
                    edit.page { it.copy(actions = p) }
                }, cell(), subtitle = p.description) {
                    ActionsPicture(r, p)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("Плавающая «Смотреть»", d.floatingPlay) {
                tick()
                edit.page { it.copy(floatingPlay = !it.floatingPlay) }
            }
        }
        if (d.floatingPlay) {
            SmallChoices(PlayPlace.entries.map { it to it.title }, d.playPlace) { v -> edit.page { it.copy(playPlace = v) } }
        }
        RowTitle("Моя оценка")
        SmallChoices(MyScorePlace.entries.map { it to it.title }, d.myScore) { v -> edit.page { it.copy(myScore = v) } }
        Text(
            "Плавающую кнопку можно перетащить пальцем прямо на странице. Сайт источника — удержите его в «Где смотреть»",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The top of the page with «⋮» by «Назад», or the round buttons under the description. */
@Composable
private fun ActionsPicture(r: ResolvedTheme, place: ActionsPlace) {
    Column(
        Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(RoundedCornerShape(corner(10)))
            .background(r.scheme.background)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(r.scheme.surfaceContainerHighest))
            Spacer(Modifier.weight(1f))
            if (place == ActionsPlace.TOP) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(r.colors.accent), contentAlignment = Alignment.Center) {
                    Text("⋮", fontSize = 7.sp, color = r.colors.onAccent)
                }
            }
        }
        Box(Modifier.fillMaxWidth(0.75f).height(6.dp).clip(CircleShape).background(r.colors.cta))
        repeat(2) { Box(Modifier.fillMaxWidth(0.9f).height(2.dp).clip(CircleShape).background(r.scheme.onSurfaceVariant)) }
        if (place == ActionsPlace.IN_PAGE) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(3) { Box(Modifier.size(9.dp).clip(CircleShape).background(r.colors.accent)) }
            }
        }
    }
}


@Composable
private fun EpisodesPicture(r: ResolvedTheme, style: EpisodeStyle) {
    val k = 1f
    Column(
        Modifier
            .fillMaxWidth()
            .height(78.dp)
            .clip(RoundedCornerShape(corner(10)))
            .background(r.scheme.background)
            .padding(5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        when (style) {
            EpisodeStyle.ROWS -> repeat(4) { i ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape((3 * k).dp)).background(if (i == 1) r.colors.cta else r.scheme.surfaceContainerHigh))
                    Spacer(Modifier.width(3.dp))
                    Box(Modifier.fillMaxWidth(0.8f).height(3.dp).clip(CircleShape).background(r.scheme.onSurface.copy(alpha = if (i == 0) 0.4f else 0.9f)))
                }
            }
            EpisodeStyle.COMPACT -> repeat(8) { i ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(5.dp).height(2.dp).background(if (i == 2) r.colors.accent else r.scheme.onSurfaceVariant))
                    Spacer(Modifier.width(3.dp))
                    Box(Modifier.fillMaxWidth(0.85f).height(2.dp).clip(CircleShape).background(r.scheme.onSurface.copy(alpha = if (i < 2) 0.4f else 0.85f)))
                }
            }
            EpisodeStyle.GRID -> repeat(4) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    repeat(4) { i ->
                        val n = row * 4 + i
                        Box(
                            Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(2.dp))
                                .background(if (n == 3) r.colors.cta else r.scheme.surfaceContainerHigh.copy(alpha = if (n < 3) 0.5f else 1f)),
                        )
                    }
                }
            }
            EpisodeStyle.CARDS -> repeat(2) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(2) { i ->
                        Column(Modifier.weight(1f)) {
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(3.dp))
                                    .background(if (row == 0 && i == 1) r.colors.accent.copy(alpha = 0.6f) else r.scheme.surfaceContainerHighest),
                            )
                            Spacer(Modifier.height(1.dp))
                            Box(Modifier.fillMaxWidth(0.8f).height(2.dp).clip(CircleShape).background(r.scheme.onSurface))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageCoverStep(look: StudioLook, dark: Boolean, amoled: Boolean, edit: LookEdit) {
    val tick = rememberTick()
    val cover = remember { listOf(Color.hsv(294f, 0.42f, 0.8f).toArgb(), Color.hsv(334f, 0.62f, 0.3f).toArgb()) }
    Step {
        CardRow {
            CoverTint.entries.forEach { c ->
                val theme = remember(look.theme, c) {
                    when (c) {
                        CoverTint.OFF -> look.theme
                        CoverTint.ACCENT -> {
                            val (d, l) = ThemeGenerator.accentPair(cover[0])
                            look.theme.copy(accent = d, accentLight = l, wallpaper = false)
                        }
                        CoverTint.FULL -> ThemeGenerator.fromColors(cover, look.theme.name, look.theme) ?: look.theme
                    }
                }
                val r = remember(theme, dark, amoled) { resolveTheme(theme, dark, amoled) }
                ChoiceCard(c.title, look.details.cover == c, {
                    tick()
                    edit.page { it.copy(cover = c) }
                }, cell(), subtitle = c.description) {
                    PagePicture(r, look.details.header, height = 70.dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            repeat(5) { i -> Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(if (i == 0) r.colors.accent else r.scheme.surfaceContainerHighest)) }
                        }
                    }
                }
            }
        }
    }
}

// ─── Мои темы ───────────────────────────────────────────────────────────────────────────────────

@Composable
private fun MineStep(
    settings: AppSettings,
    onApply: (GalleryItem) -> Unit,
    onSave: () -> Unit,
    onShareLook: (SavedLook) -> Unit,
    onDeleteLook: (SavedLook) -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onReset: () -> Unit,
    onResetAll: () -> Unit,
) {
    var deleting by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(deleting) {
        if (deleting != null) {
            delay(4000)
            deleting = null
        }
    }
    // A reset asks for a second tap: «Ещё раз — сброс» waits 4 seconds.
    var armed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(armed) {
        if (armed != null) {
            delay(4000)
            armed = null
        }
    }
    fun twice(key: String, action: () -> Unit) {
        if (armed == key) {
            armed = null
            action()
        } else {
            armed = key
        }
    }
    Step {
        CardRow {
            QuickTile(
                if (settings.savedLooks.size >= SavedLooks.MAX) "Сохранить (старая уступит место)" else "Сохранить текущую",
                Icons.Rounded.Add,
                onSave,
                cell(),
            )
            QuickTile("Отправить другу", Icons.Rounded.Share, onShare, cell())
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChipIcon("Скопировать код", Icons.Rounded.ContentCopy, onCopy)
            ToggleChipIcon("Вставить код", Icons.Rounded.ContentPaste, onPaste)
            ToggleChipIcon(if (armed == "colors") "Ещё раз — сброс" else "Сбросить цвета", Icons.Rounded.RestartAlt) { twice("colors", onReset) }
            ToggleChipIcon(if (armed == "all") "Ещё раз — сброс всего" else "Сбросить всё", Icons.Rounded.RestartAlt) { twice("all", onResetAll) }
        }
        Text(
            "«Сбросить цвета» — только тема: цвета, шрифт, скругления, стекло. «Сбросить всё» — всё оформление " +
                "как при первом запуске: и сетка карточек (отступы, высота, подписи), и главная, и нижняя панель, " +
                "и страница аниме. Стрелка «Отменить» наверху вернёт как было.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (settings.savedLooks.isEmpty()) {
            Text(
                "Сохранённые темы появятся здесь и в «Готовых»",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        settings.savedLooks.forEach { look ->
            LookRow(
                look = look,
                deleting = deleting == look.name,
                onClick = { onApply(GalleryItem(look.theme, look)) },
                onShare = { onShareLook(look) },
                onDelete = {
                    if (deleting == look.name) {
                        deleting = null
                        onDeleteLook(look)
                    } else {
                        deleting = look.name
                    }
                },
            )
        }
    }
}

@Composable
private fun ToggleChipIcon(text: String, icon: ImageVector, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = scheme.onSurface, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface, maxLines = 1)
    }
}

// ─── Картинки ───────────────────────────────────────────────────────────────────────────────────

/** A screen in a nutshell: the background, a card, a button and the accent of [r]. */
@Composable
internal fun MiniScreen(
    r: ResolvedTheme,
    theme: AppTheme,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    rounded: Boolean = true,
) {
    val k = theme.corners
    Box(
        modifier
            .then(if (rounded) Modifier.clip(RoundedCornerShape((10 * k).dp)) else Modifier)
            .background(r.scheme.background)
            .padding(6.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape((6 * k).dp))
                    .background(r.scheme.surfaceContainer),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    Modifier
                        .padding(start = 6.dp)
                        .fillMaxWidth(0.5f)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(r.colors.accent),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth(0.6f)
                    .height(10.dp)
                    .clip(RoundedCornerShape((6 * k).dp))
                    .background(r.colors.cta),
            )
        }
        if (icon != null) {
            Icon(icon, null, tint = r.scheme.onBackground, modifier = Modifier.align(Alignment.TopEnd).size(14.dp))
        }
    }
}

/**
 * «Главная» in a nutshell, drawn with the colours of [r]: the title, three posters, a button, the progress and
 * the glass bar — for the gallery and the wizard, where several themes are on screen at once.
 */
@Composable
internal fun MiniHome(r: ResolvedTheme, theme: AppTheme, modifier: Modifier = Modifier) {
    val k = theme.corners
    val family = fontFamily(theme.font)
    Box(modifier.background(r.scheme.background)) {
        Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("hikari", color = r.scheme.onBackground, fontFamily = family, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.weight(1f)) {
                repeat(2) { i ->
                    val hue = (i * 47f + 290f) % 360f
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape((6 * k).dp))
                            .background(Brush.linearGradient(listOf(Color.hsv(hue, 0.42f, 0.8f), Color.hsv((hue + 40f) % 360f, 0.62f, 0.3f)))),
                    )
                }
                Column(Modifier.weight(1.3f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape((6 * k).dp))
                            .background(r.scheme.surfaceContainer)
                            .padding(5.dp),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        Box(Modifier.fillMaxWidth(0.6f).height(3.dp).clip(CircleShape).background(r.colors.accent))
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .clip(RoundedCornerShape((6 * k).dp))
                            .background(r.colors.cta),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 5.dp)
                .fillMaxWidth(0.7f)
                .height(12.dp)
                .clip(CircleShape)
                .background(r.colors.glass)
                .border(1.dp, r.colors.glassBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                repeat(4) { i -> Box(Modifier.size(4.dp).clip(CircleShape).background(if (i == 0) r.colors.accent else r.scheme.onSurfaceVariant)) }
            }
        }
    }
}

/** A row that leads somewhere or does something: an icon, a title and a line under it. */
@Composable
internal fun ToolLink(title: String, subtitle: String?, icon: ImageVector, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(14)))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(scheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = scheme.onSurface, modifier = Modifier.size(18.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp).alpha(0.7f))
    }
}
