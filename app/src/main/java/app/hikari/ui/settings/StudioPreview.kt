package app.hikari.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hikari.data.AppSettings
import app.hikari.data.AppTab
import app.hikari.data.AppTheme
import app.hikari.data.HomeSection
import app.hikari.data.Motion
import app.hikari.data.ThemeMode
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import app.hikari.data.CoverTint
import app.hikari.data.DetailsLook
import app.hikari.data.DetailsOrder
import app.hikari.data.EpisodeStyle
import app.hikari.data.ThemeGenerator
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.details.DetailsHeaderLayout
import app.hikari.ui.details.EPISODE_CARDS
import app.hikari.ui.details.EPISODE_TILES
import app.hikari.ui.details.EpisodeCompactRow
import app.hikari.ui.details.EpisodeGridRow
import app.hikari.ui.details.EpisodeRow
import app.hikari.ui.details.HeaderChips
import app.hikari.ui.theme.AccentOverride
import app.hikari.data.FilterPlacement
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.draw.shadow
import app.hikari.data.StudioPlace
import app.hikari.data.ActionsPlace
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.MoreVert
import app.hikari.ui.BottomNavBar
import app.hikari.ui.components.ContinueFrame
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.InfoChip
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PosterFrame
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Wordmark
import app.hikari.ui.tabs
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.theme.SeasonEffects
import app.hikari.ui.theme.corner
import app.hikari.ui.theme.posterCorner
import kotlin.math.roundToInt

/** What one can tap on the preview; every part opens the tool that changes it. */
internal enum class StudioTarget(val title: String) {
    BACKGROUND("Фон"),
    CARD("Карточки"),
    TEXT("Текст"),
    BUTTON("Кнопки"),
    ACCENT("Акцент"),
    GLASS("Стекло панели"),
    POSTER("Постеры и углы"),
    BANNER("Шапка страницы"),
    FILTERS("Фильтры"),
    EPISODES("Серии"),
}

/** The screens of the preview: swiped or picked on the strip above it. */
internal enum class PreviewPage(val title: String) {
    HOME("Главная"),
    TITLE("Тайтл"),
    EPISODES("Серии"),
    SETTINGS("Другое"),
}

/** The parts of the preview that are tapped, the part that glows now and the colour of the glow. */
internal class StudioTargets(
    val onTap: (StudioTarget) -> Unit,
    val focused: StudioTarget?,
    val glow: Color,
    val phase: State<Float>,
)

internal val LocalStudioTargets = compositionLocalOf<StudioTargets?> { null }

/** The width the screens of the preview are laid out in: a phone, then made smaller to fit. */
private const val PHONE_WIDTH = 380f

/**
 * A part of the preview: a tap tells the studio which part it is, and while that part is chosen a running
 * dashed frame goes round it — on every element of the part, so one sees everything that changes together.
 */
@Composable
internal fun Modifier.studioTarget(target: StudioTarget, shape: Shape = RectangleShape): Modifier {
    val t = LocalStudioTargets.current ?: return this
    val on = t.focused == target
    val shown by animateFloatAsState(if (on) 1f else 0f, tween(260), label = "targetGlow")
    val glow = t.glow
    val phase = t.phase
    val source = remember { MutableInteractionSource() }
    return this
        .clickable(interactionSource = source, indication = null, onClickLabel = target.title) { t.onTap(target) }
        .drawWithContent {
            drawContent()
            if (shown > 0f) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, glow.copy(alpha = 0.14f * shown))
                val w = 2.5.dp.toPx()
                drawOutline(
                    outline,
                    glow.copy(alpha = shown),
                    style = Stroke(
                        width = w,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 6.dp.toPx()), -phase.value * 15.dp.toPx()),
                    ),
                )
            }
        }
}

/** The density of the screen itself: the studio and the preview do their own scaling. */
@Composable
internal fun rawDensity(): Density {
    val resources = LocalResources.current
    val config = LocalConfiguration.current
    return remember(resources, config) { Density(resources.displayMetrics.density, config.fontScale) }
}

/** The height of the phone of the preview: the whole screen fits the frame, nothing scrolls. */
private const val PHONE_HEIGHT = 700f

/**
 * The live preview: a phone with real parts of Hikari on demo data, drawn with [theme] in the light or the dark
 * mode. It stands still — the whole screen fits the frame. A tap on a part calls [onTarget]; holding a finger
 * calls [onHold] (the studio shows the theme as it was) until the finger is lifted.
 */
@Composable
internal fun StudioPreview(
    settings: AppSettings,
    theme: AppTheme,
    dark: Boolean,
    page: PreviewPage,
    focused: StudioTarget?,
    glow: Color,
    onTarget: (StudioTarget) -> Unit,
    onHold: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val ants = rememberInfiniteTransition(label = "ants")
    val phase = ants.animateFloat(0f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    val targets = StudioTargets(onTarget, focused, glow, phase)
    val hold by rememberUpdatedState(onHold)
    BoxWithConstraints(
        modifier.then(
            if (!interactive) {
                Modifier
            } else {
                Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                            }
                            true
                        }
                        if (released == null) {
                            hold(true)
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                                if (event.changes.none { it.pressed }) break
                            }
                            hold(false)
                        }
                    }
                }
            },
        ),
        contentAlignment = Alignment.Center,
    ) {
        val width = minOf(maxWidth, maxHeight * (PHONE_WIDTH / PHONE_HEIGHT))
        AnimatedContent(
            page,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
            label = "previewPage",
            modifier = Modifier.width(width).fillMaxHeight(),
        ) { p ->
            PhoneFrame(settings, theme, dark, Modifier.fillMaxSize(), targets.takeIf { interactive }) {
                PageContent(p, settings)
            }
        }
    }
}

@Composable
private fun PageContent(page: PreviewPage, settings: AppSettings) {
    when (page) {
        PreviewPage.HOME -> HomeMock(settings)
        PreviewPage.TITLE -> TitleMock(settings, toEpisodes = false)
        PreviewPage.EPISODES -> TitleMock(settings, toEpisodes = true)
        PreviewPage.SETTINGS -> SettingsMock(settings)
    }
}

/**
 * One screen of the preview: laid out [PHONE_WIDTH] wide as on a phone in the scale and the text size of
 * the theme, then made smaller to fit the frame. The effect of the theme falls over it.
 */
@Composable
internal fun PhoneFrame(
    settings: AppSettings,
    theme: AppTheme,
    dark: Boolean,
    modifier: Modifier = Modifier,
    targets: StudioTargets? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val raw = rawDensity()
    val shape = RoundedCornerShape(26.dp)
    val look = remember(settings, theme, dark) {
        settings.copy(theme = theme, themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
    }
    BoxWithConstraints(modifier.clip(shape)) {
        val frameWidth = constraints.maxWidth.toFloat()
        val scale = frameWidth / (PHONE_WIDTH * raw.density)
        CompositionLocalProvider(LocalDensity provides raw, LocalStudioTargets provides targets) {
            HikariTheme(look, scaleUi = true) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .layout { measurable, c ->
                            val w = (c.maxWidth / scale).roundToInt()
                            val h = (c.maxHeight / scale).roundToInt()
                            val placeable = measurable.measure(Constraints.fixed(w, h))
                            layout(c.maxWidth, c.maxHeight) {
                                placeable.placeWithLayer(0, 0) {
                                    scaleX = scale
                                    scaleY = scale
                                    transformOrigin = TransformOrigin(0f, 0f)
                                }
                            }
                        }
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    content()
                    SeasonEffects(theme.effect, Modifier.fillMaxSize(), animate = theme.motion != Motion.OFF)
                }
                Box(Modifier.fillMaxSize().border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape))
            }
        }
    }
}

/** A cover without a picture: a gradient of its own for every poster and a soft moon on it. */
@Composable
internal fun BoxScope.StudioCover(index: Int) {
    val hue = (index * 47f + 200f) % 360f
    Box(
        Modifier
            .matchParentSize()
            .background(Brush.linearGradient(listOf(Color.hsv(hue, 0.42f, 0.8f), Color.hsv((hue + 40f) % 360f, 0.62f, 0.3f)))),
    )
    Box(
        Modifier
            .align(BiasAlignment(0.5f, -0.45f))
            .fillMaxWidth(0.42f)
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.18f)),
    )
}

private val MOCK_TITLES = listOf(
    Triple("Сакура над рекой", "2026 · TV", "8.4"),
    Triple("Неоновый город", "12 серий", "7.9"),
    Triple("Последний поезд", "Фильм · 2024", "8.8"),
    Triple("Звёздный пёс", "2025 · TV", "8.1"),
    Triple("Летний фестиваль", "24 серии", "7.6"),
    Triple("Тихий лес", "2023 · TV", "8.0"),
)

@Composable
private fun TapText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    Text(
        text,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.studioTarget(StudioTarget.TEXT, RoundedCornerShape(6.dp)),
    )
}

/** The bottom bar of the app over the screen: its glass is what «Стекло» changes. */
@Composable
private fun BoxScope.MockBar(settings: AppSettings, tab: AppTab) {
    val t = LocalStudioTargets.current
    val list = tabs(settings.tabs)
    val selected = list.indexOfFirst { it.tab == tab }.coerceAtLeast(0)
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 12.dp)
            .studioTarget(StudioTarget.GLASS, RoundedCornerShape(corner(30))),
    ) {
        BottomNavBar(list, selected, null, style = settings.navStyle, labels = settings.navLabels, insets = false) {
            t?.onTap?.invoke(StudioTarget.GLASS)
        }
    }
}

@Composable
private fun HomeMock(settings: AppSettings) {
    val scheme = MaterialTheme.colorScheme
    val t = LocalStudioTargets.current
    fun tap(target: StudioTarget) = t?.onTap?.invoke(target) ?: Unit
    val grid = settings.grid
    val columns = if (grid.columns <= 0) 3 else grid.columns
    Box(Modifier.fillMaxSize().studioTarget(StudioTarget.BACKGROUND)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = false).padding(top = 14.dp, bottom = 96.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Wordmark(Modifier.studioTarget(StudioTarget.TEXT, RoundedCornerShape(6.dp)))
                Spacer(Modifier.weight(1f))
                if (settings.filterPlacement == FilterPlacement.TOP) {
                    GlassIconButton(
                        Icons.Rounded.Tune,
                        "Фильтры",
                        { tap(StudioTarget.FILTERS) },
                        size = 42.dp,
                        modifier = Modifier.studioTarget(StudioTarget.FILTERS, CircleShape),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                GlassIconButton(
                    Icons.Rounded.Search,
                    "Поиск",
                    { tap(StudioTarget.GLASS) },
                    size = 42.dp,
                    modifier = Modifier.studioTarget(StudioTarget.GLASS, CircleShape),
                )
            }
            Spacer(Modifier.height(10.dp))
            settings.homeSections.forEach { section ->
                when (section) {
                    HomeSection.CONTINUE -> {
                        TapText(
                            "Продолжить просмотр",
                            MaterialTheme.typography.titleLarge,
                            scheme.onBackground,
                            Modifier.padding(start = 20.dp, bottom = 8.dp),
                        )
                        Row(
                            Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start, unbounded = true).padding(start = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ContinueFrame(
                                "Сакура над рекой",
                                "Серия 5 · осталось 12 мин",
                                0.42f,
                                width = (250 * grid.shelf).dp,
                                onClick = { tap(StudioTarget.ACCENT) },
                                modifier = Modifier.studioTarget(StudioTarget.ACCENT, RoundedCornerShape(corner(18))),
                            ) { StudioCover(0) }
                            ContinueFrame("Неоновый город", "Серия 2", 0.7f, width = (250 * grid.shelf).dp, onClick = { tap(StudioTarget.ACCENT) }) {
                                StudioCover(1)
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    HomeSection.LISTING -> {
                        Box(Modifier.padding(start = 20.dp)) {
                            if (settings.filterPlacement != FilterPlacement.TOP) {
                                Pill(
                                    "Онгоинги · фильтры и сортировка",
                                    false,
                                    { tap(StudioTarget.FILTERS) },
                                    Modifier.studioTarget(StudioTarget.FILTERS, CircleShape),
                                    icon = Icons.Rounded.Tune,
                                )
                            } else {
                                TapText("Онгоинги", MaterialTheme.typography.titleLarge, scheme.onBackground)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }
            Column(Modifier.padding(horizontal = grid.edge.dp), verticalArrangement = Arrangement.spacedBy(grid.gapY.dp)) {
                repeat(3) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(grid.gapX.dp)) {
                        repeat(columns) { col ->
                            val i = row * columns + col
                            val (title, subtitle, score) = MOCK_TITLES[i % MOCK_TITLES.size]
                            PosterFrame(
                                title = title,
                                badge = if (settings.posterScore) "★ $score" else null,
                                subtitle = subtitle.takeIf { settings.posterSubtitle },
                                inLibrary = i == 1,
                                look = grid,
                                onClick = { tap(StudioTarget.POSTER) },
                                modifier = Modifier.weight(1f).studioTarget(StudioTarget.POSTER, RoundedCornerShape(posterCorner(grid))),
                            ) { StudioCover(i + 2) }
                        }
                    }
                }
            }
        }
        if (settings.filterPlacement == FilterPlacement.FLOATING) {
            // The floating button, as it stands once the row of the filters has scrolled away.
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 96.dp)
                    .size(56.dp)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Hikari.colors.glass)
                    .studioTarget(StudioTarget.FILTERS, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Tune, "Фильтры", tint = MaterialTheme.colorScheme.onSurface) }
        }
        MockBar(settings, AppTab.HOME)
    }
}

/** The episodes of the mock-up of the anime page: one seen, one half watched (the next), the rest new. */
private val MOCK_EPISODES = listOf(
    "Письма без адреса", "Фонари над водой", "Последний трамвай", "Сад на крыше", "Дождь в июле",
    "Тихая станция", "Старый маяк", "Фестиваль", "Обещание", "Утро",
).mapIndexed { i, name ->
    EpisodeEntity(
        id = i + 1L,
        animeId = 0,
        url = "",
        name = name,
        episodeNumber = i + 1f,
        seen = i < 4,
        lastPositionMs = if (i == 4) 9 * 60_000L else 0,
        durationMs = 24 * 60_000L,
    )
}

/** The colours of the cover of the mock-up: what «Вся страница» and «Только акцент» take. */
private val MOCK_COVER = listOf(Color.hsv(294f, 0.42f, 0.8f).toArgb(), Color.hsv(334f, 0.62f, 0.3f).toArgb())

/**
 * The anime page drawn with the very parts of the real page: the header, the buttons, the description and the
 * episodes in the style of «Страница аниме», in the cover colours when asked. [toEpisodes] shows it scrolled down to
 * the episodes (the page «Серии» of the preview).
 */
@Composable
private fun TitleMock(settings: AppSettings, toEpisodes: Boolean) {
    val look = settings.details
    when (look.cover) {
        CoverTint.FULL -> {
            val theme = remember(settings.theme) { ThemeGenerator.fromColors(MOCK_COVER, settings.theme.name, settings.theme) ?: settings.theme }
            HikariTheme(settings.copy(theme = theme), scaleUi = false) { TitlePage(look, toEpisodes) }
        }
        CoverTint.ACCENT -> AccentOverride(Color(MOCK_COVER[0])) { TitlePage(look, toEpisodes) }
        CoverTint.OFF -> TitlePage(look, toEpisodes)
    }
}

@Composable
private fun TitlePage(look: DetailsLook, toEpisodes: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val t = LocalStudioTargets.current
    fun tap(target: StudioTarget) = t?.onTap?.invoke(target) ?: Unit
    val scroll = rememberScrollState()
    var episodesAt by remember { mutableIntStateOf(-1) }
    LaunchedEffect(toEpisodes, episodesAt) {
        scroll.scrollTo(if (toEpisodes && episodesAt > 0) episodesAt else 0)
    }

    @Composable
    fun Info() {
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (look.order == DetailsOrder.EPISODES_FIRST) {
                TapText("О тайтле", MaterialTheme.typography.titleLarge, scheme.onBackground, Modifier.padding(top = 20.dp, bottom = 4.dp))
            }
            if (look.genres) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    InfoChip("Драма", Modifier.studioTarget(StudioTarget.ACCENT, RoundedCornerShape(corner(10))))
                    InfoChip("Повседневность")
                    InfoChip("Романтика")
                }
            }
            Spacer(Modifier.height(14.dp))
            TapText(
                "Весной над рекой цветёт сакура, и в маленьком городе снова начинается фестиваль. Хару находит в старом " +
                    "доме письма, которые никто не прочитал, и решает отыскать каждого, кому они были написаны. " +
                    "Так начинается лето, которое изменит всех.",
                MaterialTheme.typography.bodyMedium,
                scheme.onSurfaceVariant,
                maxLines = if (look.descriptionLines == 0) 8 else look.descriptionLines,
            )
            if (look.descriptionLines != 0) {
                Text("Читать полностью", style = MaterialTheme.typography.labelLarge, color = Hikari.colors.accent, modifier = Modifier.padding(top = 4.dp))
            }
            if (look.scores) {
                Text("Оценки: Shikimori 8.4 · MAL 8.2", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            if (look.studio == StudioPlace.IN_DESCRIPTION) {
                Text("Студия: Kyoto Animation", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            if (look.actions == ActionsPlace.IN_PAGE) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                    GlassIconButton(Icons.Rounded.Language, "Shikimori", { tap(StudioTarget.GLASS) }, size = 40.dp)
                    GlassIconButton(Icons.Rounded.Share, "Поделиться", { tap(StudioTarget.GLASS) }, size = 40.dp)
                    GlassIconButton(Icons.Rounded.TravelExplore, "Где смотреть", { tap(StudioTarget.GLASS) }, size = 40.dp)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().studioTarget(StudioTarget.BACKGROUND)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll, enabled = false).padding(bottom = 24.dp)) {
            DetailsHeaderLayout(
                style = look.header,
                top = 64.dp,
                title = "Сакура над рекой",
                subtitle = "Kawa no Sakura",
                extra = "Студия: Kyoto Animation".takeIf { look.studio == StudioPlace.UNDER_TITLE },
                posterScale = look.posterScale,
                titleScale = look.titleScale,
                dim = look.bannerDim,
                chips = {
                    if (look.headerChips) HeaderChips(look.header) {
                        InfoChip("8.4", Modifier.studioTarget(StudioTarget.ACCENT, RoundedCornerShape(corner(10))), icon = Icons.Rounded.Star)
                        InfoChip("TV · 2026")
                        InfoChip("12 серий")
                    }
                },
                backdrop = { _ -> StudioCover(5) },
                poster = { StudioCover(2) },
                modifier = Modifier.studioTarget(StudioTarget.BANNER),
                titleModifier = Modifier.studioTarget(StudioTarget.TEXT, RoundedCornerShape(6.dp)),
                posterModifier = Modifier.studioTarget(StudioTarget.POSTER, RoundedCornerShape(corner(20))),
            )
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(
                    "Смотреть серию 5",
                    { tap(StudioTarget.BUTTON) },
                    Modifier.weight(1f).studioTarget(StudioTarget.BUTTON, CircleShape),
                    icon = Icons.Rounded.PlayArrow,
                )
                Spacer(Modifier.width(10.dp))
                GlassIconButton(Icons.Rounded.Star, "В библиотеку", { tap(StudioTarget.GLASS) }, size = 52.dp, modifier = Modifier.studioTarget(StudioTarget.GLASS, CircleShape))
            }
            if (look.order == DetailsOrder.INFO_FIRST) Info()
            Column(
                Modifier
                    .onGloballyPositioned { episodesAt = it.positionInParent().y.toInt() }
                    .studioTarget(StudioTarget.EPISODES, RoundedCornerShape(corner(18))),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp)) {
                    Column {
                        TapText("Серии", MaterialTheme.typography.titleLarge, scheme.onBackground)
                        Text("Просмотрено 4 из 12", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                val target = 4
                when (look.episodes) {
                    EpisodeStyle.ROWS -> MOCK_EPISODES.take(6).forEachIndexed { i, ep ->
                        EpisodeRow(ep, isTarget = i == target, onClick = { tap(StudioTarget.EPISODES) }, onSeen = {}, onPreviousSeen = {}, look = look)
                    }
                    EpisodeStyle.COMPACT -> MOCK_EPISODES.forEachIndexed { i, ep ->
                        EpisodeCompactRow(ep, i == target, { tap(StudioTarget.EPISODES) }, {}, dimSeen = look.dimSeen)
                    }
                    EpisodeStyle.GRID, EpisodeStyle.CARDS -> {
                        val n = if (look.episodes == EpisodeStyle.GRID) look.tileColumns else EPISODE_CARDS
                        val shown = if (look.episodes == EpisodeStyle.GRID) MOCK_EPISODES else MOCK_EPISODES.take(6)
                        shown.chunked(n).forEachIndexed { row, chunk ->
                            EpisodeGridRow(
                                look,
                                chunk,
                                chunk.indices.map { row * n + it == target },
                                { tap(StudioTarget.EPISODES) },
                                { _, _ -> },
                            )
                        }
                    }
                }
            }
            if (look.order == DetailsOrder.EPISODES_FIRST) Info()
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(
                Icons.AutoMirrored.Rounded.ArrowBack,
                "Назад",
                { tap(StudioTarget.GLASS) },
                tint = Color.White,
                size = 42.dp,
                modifier = Modifier.studioTarget(StudioTarget.GLASS, CircleShape),
            )
            Spacer(Modifier.weight(1f))
            GlassIconButton(Icons.Rounded.Tune, "Настроить страницу", { tap(StudioTarget.BANNER) }, tint = Color.White, size = 42.dp)
            if (look.actions == ActionsPlace.TOP) {
                Spacer(Modifier.width(8.dp))
                GlassIconButton(Icons.Rounded.MoreVert, "Ещё", { tap(StudioTarget.GLASS) }, tint = Color.White, size = 42.dp)
            }
        }
    }
}

@Composable
private fun SettingsMock(settings: AppSettings) {
    val scheme = MaterialTheme.colorScheme
    val colors = Hikari.colors
    val t = LocalStudioTargets.current
    fun tap(target: StudioTarget) = t?.onTap?.invoke(target) ?: Unit

    @Composable
    fun MockGroup(title: String, content: @Composable () -> Unit) {
        TapText(title, MaterialTheme.typography.labelLarge, scheme.onSurfaceVariant, Modifier.padding(start = 6.dp, bottom = 8.dp, top = 6.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(corner(22)))
                .background(scheme.surfaceContainer)
                .studioTarget(StudioTarget.CARD, RoundedCornerShape(corner(22)))
                .padding(vertical = 6.dp),
        ) { content() }
    }

    @Composable
    fun MockSwitch(title: String, subtitle: String, on: Boolean) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = on,
                onCheckedChange = { tap(StudioTarget.BUTTON) },
                colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent, uncheckedTrackColor = scheme.surfaceContainerHighest),
                modifier = Modifier.studioTarget(StudioTarget.BUTTON, CircleShape),
            )
        }
    }

    Box(Modifier.fillMaxSize().studioTarget(StudioTarget.BACKGROUND)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = false).padding(start = 16.dp, end = 16.dp, bottom = 96.dp)) {
            Spacer(Modifier.height(16.dp))
            TapText("Другое", MaterialTheme.typography.headlineMedium, scheme.onBackground, Modifier.padding(start = 4.dp))
            Spacer(Modifier.height(10.dp))
            MockGroup("Оформление") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Тема", style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                        Text(Hikari.theme.name, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
                MockSwitch("Чёрный AMOLED-фон", "Глубокий чёрный для OLED-экранов", settings.amoled)
            }
            Spacer(Modifier.height(14.dp))
            MockGroup("Плеер") {
                MockSwitch("Пропускать опенинги", "Сразу к серии", true)
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Яркость субтитров", style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                    Slider(
                        value = 0.62f,
                        onValueChange = { tap(StudioTarget.BUTTON) },
                        colors = SliderDefaults.colors(
                            thumbColor = colors.cta,
                            activeTrackColor = colors.cta,
                            inactiveTrackColor = scheme.surfaceContainerHigh,
                        ),
                        modifier = Modifier.studioTarget(StudioTarget.BUTTON, CircleShape),
                    )
                }
                Row(Modifier.padding(start = 16.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Авто", true, { tap(StudioTarget.BUTTON) })
                    Pill("1080p", false, { tap(StudioTarget.CARD) })
                    Pill("720p", false, { tap(StudioTarget.CARD) })
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(corner(18)))
                    .background(colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.12f))
                    .studioTarget(StudioTarget.ACCENT, RoundedCornerShape(corner(18)))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(colors.accent))
                Spacer(Modifier.width(10.dp))
                Text("Вышла 6 серия «Сакура над рекой»", style = MaterialTheme.typography.bodyMedium, color = scheme.onBackground)
            }
        }
        MockBar(settings, AppTab.SETTINGS)
    }
}

/** A small swatch of a colour with a frame: used by the tools. */
@Composable
internal fun ColorDot(color: Color, size: Dp, modifier: Modifier = Modifier, selected: Boolean = false) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            .border(if (selected) 2.5.dp else 1.dp, if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.outlineVariant, CircleShape),
    )
}
