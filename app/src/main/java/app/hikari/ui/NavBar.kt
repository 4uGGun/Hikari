package app.hikari.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import app.hikari.data.AppTab
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlin.reflect.KClass

internal data class Tab(val tab: AppTab, val route: Any, val routeClass: KClass<*>, val icon: ImageVector, val badge: Int = 0) {
    val label: String get() = tab.title
}

internal val AppTab.icon: ImageVector
    get() = when (this) {
        AppTab.HOME -> Icons.Rounded.Home
        AppTab.SEARCH -> Icons.Rounded.Search
        AppTab.SOURCES -> Icons.Rounded.Extension
        AppTab.FAVORITES -> Icons.Rounded.Star
        AppTab.ACTIVITY -> Icons.Rounded.Subscriptions
        AppTab.UPDATES -> Icons.Rounded.Notifications
        AppTab.HISTORY -> Icons.Rounded.History
        AppTab.SHORTS -> Icons.Rounded.SlowMotionVideo
        AppTab.SETTINGS -> Icons.Rounded.MoreHoriz
    }

internal fun AppTab.toTab(): Tab = when (this) {
    AppTab.HOME -> Tab(this, HomeRoute, HomeRoute::class, icon)
    AppTab.SEARCH -> Tab(this, SearchTabRoute, SearchTabRoute::class, icon)
    AppTab.SOURCES -> Tab(this, SourcesTabRoute, SourcesTabRoute::class, icon)
    AppTab.FAVORITES -> Tab(this, FavoritesRoute, FavoritesRoute::class, icon)
    AppTab.ACTIVITY -> Tab(this, ActivityRoute, ActivityRoute::class, icon)
    AppTab.UPDATES -> Tab(this, UpdatesRoute, UpdatesRoute::class, icon)
    AppTab.HISTORY -> Tab(this, HistoryRoute, HistoryRoute::class, icon)
    AppTab.SHORTS -> Tab(this, ShortsRoute, ShortsRoute::class, icon)
    AppTab.SETTINGS -> Tab(this, MoreRoute, MoreRoute::class, icon)
}

/** The bottom tabs chosen in «Другое → Оформление». */
internal fun tabs(list: List<AppTab> = AppTab.DEFAULT): List<Tab> = list.map { it.toTab() }

/** Room the screens leave under their content for the bar. */
internal fun bottomBarSpace(style: NavBarStyle, navInset: Dp): Dp = when (style) {
    NavBarStyle.FLOATING -> NavBarHeight + NavBarMargin + navInset + 16.dp
    NavBarStyle.FULL -> NavBarHeight + navInset + 16.dp
}

/** Where snackbars sit above the bar. */
internal fun snackbarLift(style: NavBarStyle): Dp = when (style) {
    NavBarStyle.FLOATING -> NavBarHeight + NavBarMargin + 10.dp
    NavBarStyle.FULL -> NavBarHeight + 12.dp
}

/**
 * The bottom bar. [NavBarStyle.FLOATING] is a glass capsule above the content with a pill that slides to the
 * selected tab (or grows into «icon + name» when only the selected tab is signed); [NavBarStyle.FULL] is the
 * calm full-width bar. [insets] — keep clear of the system navigation bar (off for previews).
 */
@Composable
internal fun BottomNavBar(
    tabs: List<Tab>,
    selected: Int,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    style: NavBarStyle = NavBarStyle.FLOATING,
    labels: NavLabels = NavLabels.ALWAYS,
    insets: Boolean = true,
    onSelect: (Int) -> Unit,
) {
    when (style) {
        NavBarStyle.FLOATING -> FloatingBar(tabs, selected, hazeState, modifier, labels, insets, onSelect)
        NavBarStyle.FULL -> FullBar(tabs, selected, hazeState, modifier, labels, insets, onSelect)
    }
}

private val Bouncy = spring<Dp>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)

@Composable
private fun Modifier.glass(hazeState: HazeState?): Modifier {
    val colors = Hikari.colors
    return this
        .then(
            if (hazeState != null) Modifier.hazeEffect(hazeState, HazeMaterials.ultraThin(MaterialTheme.colorScheme.background))
            else Modifier,
        )
        .background(colors.glass)
}

@Composable
private fun tabTint(selected: Boolean): Color {
    val tint by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        tween(180),
        label = "tabTint",
    )
    return tint
}

@Composable
private fun FloatingBar(
    tabs: List<Tab>,
    selected: Int,
    hazeState: HazeState?,
    modifier: Modifier,
    labels: NavLabels,
    insets: Boolean,
    onSelect: (Int) -> Unit,
) {
    val colors = Hikari.colors
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .fillMaxWidth()
            .then(if (insets) Modifier.navigationBarsPadding() else Modifier)
            .padding(start = 16.dp, end = 16.dp, bottom = NavBarMargin),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier
                // Few tabs: a compact capsule in the middle instead of a long empty bar.
                .widthIn(max = (tabs.size * 92).dp + 12.dp)
                .fillMaxWidth()
                .height(NavBarHeight)
                .shadow(14.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(shape)
                .glass(hazeState)
                .border(1.dp, colors.glassBorder, shape)
                .padding(6.dp),
        ) {
            if (labels == NavLabels.SELECTED) ExpandingTabs(tabs, selected, onSelect)
            else SlidingTabs(tabs, selected, labels == NavLabels.ALWAYS, onSelect)
        }
    }
}

/** Equal tabs, one pill gliding under the selected one. */
@Composable
private fun SlidingTabs(tabs: List<Tab>, selected: Int, showLabels: Boolean, onSelect: (Int) -> Unit) {
    val pillShape = RoundedCornerShape(percent = 50)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val count = tabs.size.coerceAtLeast(1)
        val width = maxWidth / count
        val x by animateDpAsState(width * selected.coerceIn(0, count - 1), Bouncy, label = "tabPill")
        if (selected in tabs.indices) {
            Box(
                Modifier
                    .offset(x = x)
                    .width(width)
                    .fillMaxHeight()
                    .clip(pillShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)),
            )
        }
        Row(Modifier.fillMaxSize()) {
            tabs.forEachIndexed { index, tab ->
                val isSelected = index == selected
                val tint = tabTint(isSelected)
                val scale by animateFloatAsState(if (isSelected) 1f else 0.92f, spring(dampingRatio = 0.5f), label = "tabScale")
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .selectable(
                            selected = isSelected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) { onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    TabIcon(tab, if (showLabels) null else tab.label, tint, if (showLabels) 22.dp else 25.dp, Modifier.scale(scale))
                    if (showLabels) {
                        Spacer(Modifier.height(2.dp))
                        TabLabel(
                            tab.label,
                            MaterialTheme.typography.labelSmall,
                            tint,
                            if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Icons only; the selected tab grows into a pill with its name. */
@Composable
private fun ExpandingTabs(tabs: List<Tab>, selected: Int, onSelect: (Int) -> Unit) {
    val pillShape = RoundedCornerShape(percent = 50)
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        tabs.forEachIndexed { index, tab ->
            val isSelected = index == selected
            val tint = tabTint(isSelected)
            val weight by animateFloatAsState(
                if (isSelected) (if (tabs.size >= 5) 2.7f else 2.2f) else 1f,
                spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                label = "tabWeight",
            )
            val pill by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f) else Color.Transparent,
                tween(200),
                label = "tabPill",
            )
            Row(
                Modifier
                    .weight(weight)
                    .fillMaxHeight()
                    .clip(pillShape)
                    .background(pill)
                    .selectable(
                        selected = isSelected,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                    ) { onSelect(index) }
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TabIcon(tab, if (isSelected) null else tab.label, tint, 23.dp)
                AnimatedVisibility(
                    visible = isSelected,
                    enter = fadeIn(tween(180)) + expandHorizontally(tween(220)),
                    exit = fadeOut(tween(120)) + shrinkHorizontally(tween(200)),
                ) {
                    TabLabel(tab.label, MaterialTheme.typography.labelLarge, tint, FontWeight.Bold, Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** The full-width bar: equal items, the selected one is bright with a subtle pill behind the icon. */
@Composable
private fun FullBar(
    tabs: List<Tab>,
    selected: Int,
    hazeState: HazeState?,
    modifier: Modifier,
    labels: NavLabels,
    insets: Boolean,
    onSelect: (Int) -> Unit,
) {
    val colors = Hikari.colors
    Column(modifier.fillMaxWidth().glass(hazeState)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.glassBorder))
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (insets) Modifier.navigationBarsPadding() else Modifier)
                .height(NavBarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, tab ->
                val isSelected = index == selected
                val tint = tabTint(isSelected)
                val pill by animateColorAsState(if (isSelected) colors.soft else Color.Transparent, tween(180), label = "tabPill")
                val showLabel = labels == NavLabels.ALWAYS || (labels == NavLabels.SELECTED && isSelected)
                Column(
                    Modifier
                        .weight(1f)
                        .height(NavBarHeight)
                        .selectable(
                            selected = isSelected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) { onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 56.dp, height = 32.dp)
                            .clip(RoundedCornerShape(corner(16)))
                            .background(pill),
                        contentAlignment = Alignment.Center,
                    ) {
                        TabIcon(tab, if (showLabel) null else tab.label, tint, 22.dp)
                    }
                    AnimatedVisibility(
                        visible = showLabel,
                        enter = fadeIn(tween(160)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
                    ) {
                        TabLabel(
                            tab.label,
                            MaterialTheme.typography.labelSmall,
                            tint,
                            if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** A tab name that shrinks to fit («Уведомления» on a narrow tab) instead of being cut. */
@Composable
private fun TabLabel(text: String, style: TextStyle, color: Color, weight: FontWeight, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier = modifier,
        style = style.copy(fontWeight = weight),
        color = { color },
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

/** The tab icon with the number of new things (new episodes for «Уведомления»). */
@Composable
private fun TabIcon(tab: Tab, description: String?, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier) {
        Icon(tab.icon, contentDescription = description, tint = tint, modifier = Modifier.size(size))
        if (tab.badge > 0) {
            val colors = Hikari.colors
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 7.dp, y = (-4).dp)
                    .height(15.dp)
                    .widthIn(min = 15.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(colors.cta)
                    .padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    if (tab.badge > 99) "99+" else tab.badge.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold, lineHeight = 9.sp),
                    color = { colors.onCta },
                    maxLines = 1,
                )
            }
        }
    }
}
