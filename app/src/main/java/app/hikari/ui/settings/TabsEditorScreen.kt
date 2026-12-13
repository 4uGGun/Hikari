package app.hikari.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.data.AppSettings
import app.hikari.data.AppTab
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.data.SettingsRepository
import app.hikari.ui.BottomNavBar
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.ReorderScroll
import app.hikari.ui.components.ReorderableColumn
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.icon
import app.hikari.ui.tabs
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch

/** «Другое → Оформление»: which screens are on the bottom bar, in what order, and how the bar looks. */
@Composable
fun TabsEditorScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = context.container.settings
    val settings by repo.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    TabsEditorContent(settings, repo, onBack) {
        repo.resetTabs()
        scope.launch { snackbar.showSnackbar("Вкладки — как при установке") }
    }
}

/** Where a tab is added: before «Другое» when they close the bar. */
internal fun withTab(tabs: List<AppTab>, tab: AppTab): List<AppTab> {
    if (tab in tabs) return tabs
    val at = if (tabs.lastOrNull() == AppTab.SETTINGS) tabs.lastIndex else tabs.size
    return AppTab.normalize(tabs.toMutableList().apply { add(at, tab) })
}

@Composable
fun TabsEditorContent(settings: AppSettings, repo: SettingsRepository?, onBack: () -> Unit, onReset: () -> Unit = { repo?.resetTabs() }) {
    val list = rememberLazyListState()
    val reorder = remember(list) { ReorderScroll(list) }
    val tabs = settings.tabs
    val start = settings.effectiveStartTab
    val more = AppTab.entries.filter { it !in tabs }
    val full = tabs.size >= AppTab.MAX
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Вкладки", onBack = onBack, subtitle = "Нижняя панель") {
            TextButton(onClick = onReset) {
                Text("Сбросить", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LazyColumn(
            state = list,
            modifier = reorder.modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = navInset + 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "preview") { BarPreview(settings) }
            item(key = "on") {
                Column {
                    Label("На панели", "${tabs.size} из ${AppTab.MAX}")
                    ReorderableColumn(
                        items = tabs,
                        keyOf = { it.name },
                        onMove = { repo?.setTabs(it) },
                        scroll = reorder,
                    ) { tab, dragging, dragModifier ->
                        TabRow(
                            tab = tab,
                            modifier = dragModifier,
                            dragging = dragging,
                            handle = true,
                            badge = if (tab == start) "При запуске" else null,
                        ) {
                            if (tab.required) {
                                Icon(
                                    Icons.Rounded.Lock,
                                    "Всегда на панели",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp).size(18.dp),
                                )
                            } else {
                                RoundAction(Icons.Rounded.Remove, "Убрать «${tab.title}»", enabled = tabs.size > AppTab.MIN) {
                                    repo?.setTabs(tabs - tab)
                                }
                            }
                        }
                    }
                    Hint("Удерживайте вкладку и перетащите, чтобы поменять порядок. «Другое» всегда на панели.")
                }
            }
            if (more.isNotEmpty()) {
                item(key = "more") {
                    Column(Modifier.animateContentSize()) {
                        Label("Можно добавить", null)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            more.forEach { tab ->
                                TabRow(tab = tab, modifier = Modifier, dragging = false, handle = false, badge = null, dimmed = full) {
                                    RoundAction(Icons.Rounded.Add, "Добавить «${tab.title}»", enabled = !full, accent = true) {
                                        repo?.setTabs(withTab(tabs, tab))
                                    }
                                }
                            }
                        }
                        if (full) Hint("На панели уже ${AppTab.MAX} вкладок — уберите одну, чтобы добавить другую.")
                    }
                }
            }
            if (AppTab.ACTIVITY in tabs || AppTab.isSplit(tabs)) {
                item(key = "activity") {
                    val split = AppTab.isSplit(tabs)
                    val can = split || AppTab.canSplit(tabs)
                    Group("Активность") {
                        SwitchRow(
                            "Новое и История — отдельно",
                            when {
                                split -> "Две вкладки вместо «Активности». Выключите — снова будет одна"
                                !can -> "На панели нет места: уберите одну вкладку, чтобы разделить"
                                tabs.size >= AppTab.MAX -> "Две вкладки вместо «Активности». «Поиск» уйдёт с панели — он остаётся кнопкой на Главной"
                                else -> "Две вкладки вместо «Активности»"
                            },
                            checked = split,
                            enabled = can,
                        ) { on -> repo?.setTabs(if (on) AppTab.split(tabs) else AppTab.join(tabs)) }
                    }
                }
            }
            item(key = "look") {
                Group("Вид") {
                    ChoiceRow(
                        "Панель",
                        NavBarStyle.entries.map { it.title },
                        NavBarStyle.entries.indexOf(settings.navStyle),
                        description = if (settings.navStyle == NavBarStyle.FLOATING) "Стеклянная капсула над содержимым" else "Классическая панель у края экрана",
                    ) { repo?.setNavStyle(NavBarStyle.entries[it]) }
                    ChoiceRow(
                        "Подписи",
                        NavLabels.entries.map { it.title },
                        NavLabels.entries.indexOf(settings.navLabels),
                    ) { repo?.setNavLabels(NavLabels.entries[it]) }
                    ChoiceRow(
                        "Открывать при запуске",
                        tabs.map { it.title },
                        tabs.indexOf(start),
                        description = "С какой вкладки начинается Hikari — со следующего запуска",
                    ) { repo?.setStartTab(tabs[it]) }
                }
            }
        }
    }
}

/** The bar as it will look, over a sketch of a screen; tabs can be tapped. */
@Composable
private fun BarPreview(settings: AppSettings) {
    val tabs = remember(settings.tabs) { tabs(settings.tabs) }
    var selected by remember { mutableIntStateOf(settings.tabs.indexOf(settings.effectiveStartTab).coerceAtLeast(0)) }
    val haze = rememberHazeState()
    val colors = Hikari.colors
    val shape = RoundedCornerShape(corner(24))
    Box(
        Modifier
            .fillMaxWidth()
            .height(168.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, colors.glassBorder, shape),
    ) {
        // A sketch of a screen under the bar: a row of posters.
        Row(
            Modifier
                .fillMaxSize()
                .hazeSource(haze)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            repeat(4) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(corner(14)))
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    colors.accent.copy(alpha = 0.55f - i * 0.1f),
                                    MaterialTheme.colorScheme.surfaceContainerHighest,
                                ),
                            ),
                        ),
                )
            }
        }
        BottomNavBar(
            tabs = tabs,
            selected = selected.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)),
            hazeState = haze,
            modifier = Modifier.align(Alignment.BottomCenter),
            style = settings.navStyle,
            labels = settings.navLabels,
            insets = false,
        ) { selected = it }
    }
}

@Composable
private fun Label(title: String, trailing: String?) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
    )
}

@Composable
private fun TabRow(
    tab: AppTab,
    modifier: Modifier,
    dragging: Boolean,
    handle: Boolean,
    badge: String?,
    dimmed: Boolean = false,
    action: @Composable () -> Unit,
) {
    val colors = Hikari.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(18)))
            .background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = if (handle) 6.dp else 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (handle) {
            Icon(
                Icons.Rounded.DragIndicator,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.soft)
                .alpha(if (dimmed) 0.5f else 1f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(tab.icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(if (dimmed) 0.5f else 1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tab.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(corner(7)))
                            .background(colors.accent.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Text(tab.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        Spacer(Modifier.width(8.dp))
        action()
    }
}

@Composable
private fun RoundAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = Hikari.colors
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (accent && enabled) colors.cta else MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, onClickLabel = description, onClick = onClick)
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (accent && enabled) colors.onCta else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
        )
    }
}
