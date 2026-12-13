package app.hikari.ui.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.data.AppSettings
import app.hikari.data.AppTheme
import app.hikari.data.ClassicAccents
import app.hikari.data.EditHistory
import app.hikari.data.SavedLook
import app.hikari.data.SeasonEffect
import app.hikari.data.SettingsRepository
import app.hikari.data.StudioLook
import app.hikari.data.ThemeCodes
import app.hikari.data.ThemeGenerator
import app.hikari.data.ThemeMode
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.HikariLook
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.theme.corner
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * «Тема и раскладка»: built like the wizard. A big phone on top that stands still — real parts of Hikari on
 * demo data — and one step at a time under it: big pictures to tap instead of long lists of switches. Steps are
 * swiped or picked on the strip; a tap on any part of the phone opens the step that changes it. Every change
 * shows at once, «Отменить» and «Повторить» undo it, and a finger held on the phone shows how it was.
 */
@Composable
fun ThemeEditorScreen(onBack: () -> Unit, onOpenTabs: () -> Unit = {}, initialSection: String? = null) {
    val repo = LocalContext.current.container.settings
    val settings by repo.state.collectAsStateWithLifecycle()
    val section = remember(initialSection) { StudioSection.entries.firstOrNull { it.name == initialSection } ?: StudioSection.READY }
    ThemeStudioContent(settings, repo, onBack, onOpenTabs, initialSection = section)
}

/**
 * The studio itself. [repo] is null in the screenshot tests: changes then live only on screen.
 * [initialSection], [initialEditing] and [initialTarget] open it on a given step (the tests show the steps).
 */
@Composable
internal fun ThemeStudioContent(
    settings: AppSettings,
    repo: SettingsRepository?,
    onBack: () -> Unit,
    onOpenTabs: () -> Unit = {},
    initialSection: StudioSection = StudioSection.READY,
    initialEditing: ColorFocus? = null,
    initialTarget: StudioTarget? = null,
) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val appDark = Hikari.colors.isDark

    var history by remember { mutableStateOf(EditHistory(StudioLook.of(settings))) }
    val original = remember { StudioLook.of(settings) }
    val draft = history.present
    var previewDark by rememberSaveable { mutableStateOf(appDark) }
    var section by rememberSaveable { mutableStateOf(initialSection) }
    var page by rememberSaveable { mutableStateOf(initialSection.page) }
    var editing by remember { mutableStateOf(initialEditing) }
    var target by remember { mutableStateOf(initialTarget) }
    var holding by remember { mutableStateOf(false) }
    var wizard by rememberSaveable { mutableStateOf(false) }
    var poster by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<AppTheme?>(null) }
    var saving by remember { mutableStateOf(false) }
    // Looks this screen wrote: their echo from the settings is not a change from outside.
    val written = remember { ArrayDeque<StudioLook>() }

    val shown = if (holding) original else draft

    fun say(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    fun push(look: StudioLook, key: String? = null) {
        history = history.push(look.copy(theme = look.theme.normalized(), grid = look.grid.normalized()), key)
    }

    // A tap on an option makes the part of the phone it changed glow for a moment.
    var flash by remember { mutableStateOf<StudioTarget?>(null) }
    var flashes by remember { mutableIntStateOf(0) }
    LaunchedEffect(flashes) {
        if (flashes > 0) {
            delay(1600)
            flash = null
        }
    }
    val edit: LookEdit = { key, block ->
        push(block(history.present), key)
        section.target?.let {
            flash = it
            flashes++
        }
    }

    // Saved a moment after the last change: dragging over the colour square does not write every frame.
    LaunchedEffect(draft) {
        delay(160)
        if (repo != null) save(repo, draft, written)
    }
    // A change from outside (a hikari://theme link, «Сетка и карточки») becomes a step that can be undone.
    val outside = StudioLook.of(settings)
    LaunchedEffect(outside) {
        if (outside != history.present && outside !in written) history = history.push(outside)
    }
    val latest by rememberUpdatedState(draft)
    DisposableEffect(Unit) {
        onDispose {
            if (repo != null) save(repo, latest, written)
            HikariLook.cornerScale = latest.theme.corners
        }
    }
    // The shapes of plain code follow the theme on screen: the old one while held, the draft otherwise.
    SideEffect { HikariLook.cornerScale = shown.theme.corners }

    // The status bar icons follow the mode the studio is drawn in.
    val view = LocalView.current
    DisposableEffect(previewDark, appDark) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.isAppearanceLightStatusBars = !previewDark
        controller?.isAppearanceLightNavigationBars = !previewDark
        onDispose {
            controller?.isAppearanceLightStatusBars = !appDark
            controller?.isAppearanceLightNavigationBars = !appDark
        }
    }

    // The step last open in each part: coming back to a part opens it again, as in a photo editor.
    val lastInGroup = remember { mutableMapOf<Int, StudioSection>() }
    fun go(next: StudioSection, showPage: Boolean = true) {
        lastInGroup[next.group] = next
        section = next
        editing = null
        if (showPage) page = next.page
    }

    fun openTarget(t: StudioTarget) {
        target = t
        when (t) {
            StudioTarget.BACKGROUND, StudioTarget.CARD, StudioTarget.BUTTON -> {
                go(StudioSection.COLORS, showPage = false)
                editing = ColorFocus.Slot(
                    when (t) {
                        StudioTarget.BACKGROUND -> ColorSlot.BACKGROUND
                        StudioTarget.CARD -> ColorSlot.SURFACE
                        else -> ColorSlot.CTA
                    },
                )
            }
            StudioTarget.ACCENT -> go(StudioSection.ACCENT, showPage = false)
            StudioTarget.TEXT -> go(StudioSection.FONT, showPage = false)
            StudioTarget.GLASS -> go(StudioSection.GLASS, showPage = false)
            StudioTarget.POSTER -> go(StudioSection.POSTERS, showPage = false)
            StudioTarget.BANNER -> go(StudioSection.PAGE_HEADER, showPage = false)
            StudioTarget.EPISODES -> go(StudioSection.PAGE_EPISODES, showPage = false)
            StudioTarget.FILTERS -> go(StudioSection.FILTERS, showPage = false)
        }
    }

    fun apply(item: GalleryItem) {
        val look = item.look
        if (look != null) {
            val next = draft.copy(theme = look.theme).withLayout(look.layout)
            written.addLast(next)
            repo?.applyLook(look)
            push(next)
        } else {
            push(draft.copy(theme = item.theme))
        }
    }

    val studioLook = shown.applyTo(settings).copy(themeMode = if (previewDark) ThemeMode.DARK else ThemeMode.LIGHT)
    CompositionLocalProvider(LocalDensity provides rawDensity()) {
        HikariTheme(studioLook, scaleUi = false) {
            val scheme = MaterialTheme.colorScheme
            val glow = Hikari.colors.accent
            BoxWithConstraints(Modifier.fillMaxSize().background(scheme.background)) {
                // A colour being picked gets more room: the picker is made for a finger, the phone above shrinks a bit.
                val stepHeight = if (editing != null) (maxHeight * 0.42f).coerceIn(300.dp, 350.dp) else (maxHeight * 0.32f).coerceIn(226.dp, 282.dp)
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    StudioHeader(
                        title = section.title,
                        hint = when {
                            holding -> "Так было до правок — отпустите, чтобы вернуться"
                            target != null -> "Меняем: ${target!!.title.lowercase()}"
                            else -> section.hint
                        },
                        dark = previewDark,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo,
                        onBack = onBack,
                        onUndo = { history = history.undo() },
                        onRedo = { history = history.redo() },
                        onDark = { previewDark = !previewDark },
                    )
                    StudioPreview(
                        settings = shown.applyTo(settings),
                        theme = shown.theme,
                        dark = previewDark,
                        page = page,
                        focused = target ?: flash,
                        glow = glow,
                        onTarget = { openTarget(it) },
                        onHold = { holding = it },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    PageTabs(page) {
                        page = it
                        target = null
                    }
                    SectionStrip(section) {
                        target = null
                        go(it)
                    }
                    StepPager(
                        section = section,
                        onSection = {
                            if (it != section) {
                                target = null
                                go(it)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(stepHeight),
                    ) { s ->
                        val open = editing
                        if (open != null && s == section) {
                            ColorEditor(open, shown.theme, previewDark, settings.amoled, edit) {
                                editing = null
                                target = null
                            }
                        } else {
                            SectionContent(
                                section = s,
                                look = draft,
                                settings = settings,
                                dark = previewDark,
                                edit = edit,
                                onColor = { editing = it },
                                onWizard = { wizard = true },
                                onPoster = { poster = true },
                                onRandom = {
                                    val t = ThemeGenerator.random(base = draft.theme.copy(effect = SeasonEffect.OFF))
                                    push(draft.copy(theme = t))
                                },
                                onApply = { apply(it) },
                                onMode = { mode ->
                                    repo?.setThemeMode(mode)
                                    when (mode) {
                                        ThemeMode.DARK -> previewDark = true
                                        ThemeMode.LIGHT -> previewDark = false
                                        else -> Unit
                                    }
                                },
                                onAmoled = { repo?.setAmoled(it) },
                                onDarkHours = { from, to -> repo?.setDarkHours(from, to) },
                                onOpenTabs = onOpenTabs,
                                onSave = { saving = true },
                                onShareLook = { shareTheme(context, it.theme) },
                                onDeleteLook = { look ->
                                    repo?.deleteLook(look.name)
                                    say("«${look.name}» удалена из «Моих тем»")
                                },
                                onShare = { shareTheme(context, draft.theme) },
                                onCopy = {
                                    copyText(context, ThemeCodes.encode(draft.theme))
                                    say("Код темы скопирован")
                                },
                                onPaste = {
                                    val text = clipboardText(context)
                                    val parsed = text?.let { ThemeCodes.decode(it) }
                                    when {
                                        text.isNullOrBlank() -> say("Буфер обмена пуст — скопируйте код или ссылку на тему")
                                        parsed == null -> say("В буфере нет кода темы, или он повреждён")
                                        else -> importing = parsed
                                    }
                                },
                                onReset = {
                                    push(draft.copy(theme = AppTheme()))
                                    say("Цвета сброшены — «Отменить» наверху вернёт их")
                                },
                                onResetAll = {
                                    push(StudioLook.DEFAULT)
                                    say("Всё оформление как при первом запуске — «Отменить» наверху вернёт как было")
                                },
                            )
                        }
                    }
                    CategoryBar(section.group) { group ->
                        target = null
                        go(lastInGroup[group] ?: StudioSection.entries.first { it.group == group })
                    }
                }
            }

            // Dialogs and sheets in the theme and the mode of the studio.
            if (wizard) {
                ThemeWizard(
                    start = draft.theme,
                    settings = draft.applyTo(settings),
                    dark = previewDark,
                    onDone = { t, fine ->
                        wizard = false
                        push(draft.copy(theme = t))
                        if (fine) go(StudioSection.ACCENT)
                    },
                    onDismiss = { wizard = false },
                )
            }

            if (poster) {
                PosterThemeSheet(
                    base = draft.theme,
                    onTheme = { t ->
                        poster = false
                        push(draft.copy(theme = t))
                    },
                    onFail = { say(it) },
                    onDismiss = { poster = false },
                )
            }

            importing?.let { t ->
                ThemeImportDialog(
                    theme = t,
                    onApply = { keep ->
                        importing = null
                        push(draft.copy(theme = t))
                        if (keep) repo?.saveLook(t.name, withLayout = false, theme = t)
                        say("Тема «${t.name}» включена" + if (keep) " и сохранена в «Мои темы»" else "")
                    },
                    onDismiss = { importing = null },
                )
            }

            if (saving) {
                SaveLookDialog(
                    initialName = suggestLookName(draft.theme, settings.savedLooks),
                    onSave = { name, withLayout ->
                        saving = false
                        repo?.saveLook(name, withLayout, theme = draft.theme)
                        say("«${name.trim()}» — в «Моих темах»")
                    },
                    onDismiss = { saving = false },
                )
            }
        }
    }
}

/** Writes [look] in one go when it differs from the settings; remembers it in [written] to know its echo. */
private fun save(repo: SettingsRepository, look: StudioLook, written: ArrayDeque<StudioLook>) {
    if (StudioLook.of(repo.current) == look) return
    written.addLast(look)
    while (written.size > 12) written.removeFirst()
    repo.setStudioLook(look)
}

/** The title of the step as in the wizard, with back, undo, redo and the light or dark mode around it. */
@Composable
private fun StudioHeader(
    title: String,
    hint: String,
    dark: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    onBack: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onDark: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onBack, size = 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            AnimatedContent(title, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "stepTitle") { t ->
                Text(t, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, maxLines = 1)
            }
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onUndo, enabled = canUndo) {
            Icon(Icons.AutoMirrored.Rounded.Undo, "Отменить", modifier = Modifier.alpha(if (canUndo) 1f else 0.35f))
        }
        IconButton(onClick = onRedo, enabled = canRedo) {
            Icon(Icons.AutoMirrored.Rounded.Redo, "Повторить", modifier = Modifier.alpha(if (canRedo) 1f else 0.35f))
        }
        GlassIconButton(
            if (dark) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
            if (dark) "Показать светлую тему" else "Показать тёмную тему",
            onDark,
            size = 40.dp,
        )
    }
}

/** «Главная · Тайтл · Настройки» under the phone: small, the steps pick the screen themselves. */
@Composable
private fun PageTabs(page: PreviewPage, onPage: (PreviewPage) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        PreviewPage.entries.forEach { p ->
            val on = p == page
            Text(
                p.title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (on) scheme.surfaceContainerHighest else Color.Transparent)
                    .clickable { onPage(p) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

/** The big parts of the studio, on the bar at the very bottom, as the tools of a photo editor. */
private enum class StudioGroup(val group: Int, val title: String, val icon: ImageVector) {
    THEME(0, "Тема", Icons.Rounded.Palette),
    LAYOUT(1, "Раскладка", Icons.Rounded.Dashboard),
    PAGE(2, "Страница аниме", Icons.Rounded.Movie),
    MINE(3, "Мои темы", Icons.Rounded.Bookmarks),
}

/** The parts of the studio: the chosen one filled; its steps are on the strip above. */
@Composable
private fun CategoryBar(group: Int, onSelect: (Int) -> Unit) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 6.dp, vertical = 6.dp),
    ) {
        StudioGroup.entries.forEach { g ->
            val on = g.group == group
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(corner(14)))
                    .clickable { onSelect(g.group) }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(width = 52.dp, height = 30.dp)
                        .clip(CircleShape)
                        .background(if (on) colors.cta else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(g.icon, null, tint = if (on) colors.onCta else scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    g.title,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** The steps of the open part on one strip; the chosen one keeps in view. A part of one step has no strip. */
@Composable
private fun SectionStrip(section: StudioSection, onSelect: (StudioSection) -> Unit) {
    val colors = Hikari.colors
    val scheme = MaterialTheme.colorScheme
    val steps = remember(section.group) { StudioSection.entries.filter { it.group == section.group } }
    if (steps.size < 2) {
        Spacer(Modifier.height(6.dp))
        return
    }
    val list = rememberLazyListState()
    LaunchedEffect(section) {
        val i = steps.indexOf(section)
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.none { it.index == i && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset }) {
            list.animateScrollToItem((i - 1).coerceAtLeast(0))
        }
    }
    LazyRow(
        state = list,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        itemsIndexed(steps, key = { _, s -> s.name }) { _, s ->
            val on = s == section
            Text(
                s.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                color = if (on) colors.onCta else scheme.onSurface,
                maxLines = 1,
                modifier = Modifier
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(if (on) colors.cta else scheme.surfaceContainerHigh)
                    .clickable { onSelect(s) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

/** The steps of the open part under the phone, swiped left and right; the strip and the pager follow each other. */
@Composable
private fun StepPager(
    section: StudioSection,
    onSection: (StudioSection) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (StudioSection) -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(topStart = corner(26), topEnd = corner(26)))
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        // A new part: a new pager over its own steps.
        key(section.group) {
            val steps = remember(section.group) { StudioSection.entries.filter { it.group == section.group } }
            val pager = rememberPagerState(initialPage = steps.indexOf(section).coerceAtLeast(0)) { steps.size }
            val current by rememberUpdatedState(onSection)
            LaunchedEffect(section) {
                val i = steps.indexOf(section)
                if (i >= 0 && pager.currentPage != i) pager.animateScrollToPage(i)
            }
            LaunchedEffect(pager) {
                snapshotFlow { pager.settledPage }.collect { current(steps[it]) }
            }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { i ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    content(steps[i])
                }
            }
        }
    }
}

/**
 * A theme came by a link or a pasted code: show what it looks like and switch it on only when asked.
 * The layout (tabs, home, player) of the user stays as it is — a theme code carries only the look.
 */
@Composable
fun ThemeImportDialog(theme: AppTheme, onApply: (save: Boolean) -> Unit, onDismiss: () -> Unit) {
    var save by remember { mutableStateOf(true) }
    val dark = Hikari.colors.isDark
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Palette, null) },
        title = { Text("Тема «${theme.name}»") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ThemeSwatches(theme, dark, Modifier.fillMaxWidth().height(64.dp))
                Text(
                    themeDetails(theme),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CheckRow("Сохранить в «Мои темы»", null, save) { save = it }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(save) }) { Text("Включить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Не сейчас") } },
    )
}

/** True when the theme uses classic accent [i]: the same pair of shades, not the wallpaper. */
internal fun AppTheme.usesClassicAccent(i: Int): Boolean {
    val a = ClassicAccents.getOrNull(i) ?: return false
    return !wallpaper && accent == a.dark && accentLight == a.light
}

/** The subtitle of the theme row in the settings. */
internal fun themeSummary(theme: AppTheme): String = "${theme.name} · цвета, формы, шрифт и эффекты"

/** What the accent is used for with this theme. */
internal fun accentHint(theme: AppTheme): String = when {
    theme.wallpaper -> "Сейчас цвет берётся из обоев — выберите любой, чтобы задать свой"
    theme.colorful >= 0.5f -> "Кнопки, переключатели, прогресс и отметки"
    else -> "Прогресс и небольшие отметки — сделайте ярче в «Силе цвета»"
}

/** «Тёмная с … / Светлая с …» for the schedule mode. */
@Composable
internal fun DarkHoursRows(from: Int, to: Int, onChange: (Int, Int) -> Unit) {
    SliderRow(
        "Тёмная с",
        if (from == to) "Часы совпадают — тема всё время светлая" else "Тёмная с $from:00 до $to:00, остальное время светлая",
        HOURS,
        from,
        { "$it:00" },
    ) { onChange(it, to) }
    SliderRow("Светлая с", null, HOURS, to, { "$it:00" }) { onChange(from, it) }
}

@Composable
internal fun LookRow(look: SavedLook, deleting: Boolean, onClick: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val dark = Hikari.colors.isDark
    val error = MaterialTheme.colorScheme.error
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(14)))
            .clickable(onClick = onClick)
            .padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemeSwatches(look.theme, dark, Modifier.width(72.dp).height(44.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(look.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    deleting -> "Нажмите ещё раз, чтобы удалить"
                    look.layout != null -> "Тема и раскладка"
                    else -> "Только тема"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (deleting) error else muted,
            )
        }
        IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, "Поделиться", tint = muted) }
        IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.DeleteOutline, "Удалить", tint = if (deleting) error else muted)
        }
    }
}

@Composable
internal fun CheckRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(12)))
            .clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SaveLookDialog(initialName: String, onSave: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initialName) }
    var withLayout by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сохранить тему") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(AppTheme.MAX_NAME) },
                    label = { Text("Название") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                CheckRow("Вместе с раскладкой", "Вкладки, главная, сетка, карточки и кнопки плеера", withLayout) { withLayout = it }
                Text(
                    "Тема с тем же названием заменится",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim(), withLayout) }, enabled = name.isNotBlank()) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** What a shared theme changes, in one sentence. */
private fun themeDetails(t: AppTheme): String {
    val parts = buildList {
        add("шрифт ${t.font.title}")
        if (t.corners != 1f) add("скругление ${(t.corners * 100).roundToInt()}%")
        if (t.effect != SeasonEffect.OFF) add("эффект «${t.effect.title}»")
        if (!t.dark.isEmpty || !t.light.isEmpty) add("свои цвета")
        if (t.wallpaper) add("акцент из обоев")
    }
    return parts.joinToString(", ").replaceFirstChar { it.uppercase() } +
        ". Вкладки, главная и плеер останутся как есть"
}

/** A name for a new saved theme that does not replace an existing one. */
private fun suggestLookName(theme: AppTheme, looks: List<SavedLook>): String {
    val base = if (theme.name == AppTheme.DEFAULT_NAME) "Моя тема" else theme.name
    fun free(name: String) = looks.none { it.name.equals(name, ignoreCase = true) }
    if (free(base)) return base
    return (2..99).asSequence().map { "$base $it" }.firstOrNull { free(it) } ?: base
}

/** Sends the theme as a link; the message also explains how to paste it when the link does not open. */
private fun shareTheme(context: Context, theme: AppTheme) {
    val text = "Тема «${theme.name}» для Hikari: ${ThemeCodes.link(theme)} — если ссылка не открывается, " +
        "скопируйте это сообщение и вставьте в «Тема → Темы → Вставить код или ссылку»."
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(send, "Поделиться темой")) }
}

private fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Тема Hikari", text))
}

private fun clipboardText(context: Context): String? {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private val HOURS = (0..23).toList()
