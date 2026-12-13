package app.hikari.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner

/**
 * Pages swiped sideways tell here whether they take a drag that starts this way (positive — the finger goes
 * right). A card with its own swipe then leaves that way to the pages. Null — there are no pages around.
 */
val LocalPageSwipe = staticCompositionLocalOf<((Float) -> Boolean)?> { null }

/** Pages take a drag towards the next page while there is one, and back while there is a previous one. */
internal fun pagesTake(over: Float, canForward: Boolean, canBack: Boolean): Boolean = when {
    over < 0f -> canForward
    over > 0f -> canBack
    else -> false
}

/**
 * The main pages of a tab, swiped sideways: «Главная | Источники», «Новое | История». Big titles, the open one bright and
 * underlined in the accent — not a capsule: the capsules ([SegmentedTabs]) are the switches inside a page
 * («Каталог | В источниках», «Мои источники | Расширения»), so a page and a part of a page never look alike.
 * The buttons of the screen go on the right; long titles scroll instead of pushing them away.
 */
@Composable
fun PagesHeader(
    titles: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** The pages in the middle of the bar, [actions] at its end and [leading] at its start. */
    centered: Boolean = false,
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    if (centered) {
        Box(
            modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(Modifier.align(Alignment.CenterStart), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = leading)
            Row(verticalAlignment = Alignment.CenterVertically) {
                titles.forEachIndexed { index, title ->
                    HeaderTab(title, selected = index == selected, onClick = { onSelect(index) })
                }
            }
            Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        return
    }
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            titles.forEachIndexed { index, title ->
                HeaderTab(title, selected = index == selected, onClick = { onSelect(index) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** A big page title of [PagesHeader]: the open one is bright with a short accent line under it. */
@Composable
fun HeaderTab(title: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val color by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        tween(180),
        label = "headerTab",
    )
    val underline by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "headerTabLine")
    Column(
        modifier
            .clip(RoundedCornerShape(corner(12)))
            .clickable(onClick = onClick)
            .semantics {
                this.selected = selected
                role = Role.Tab
            }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier
                .padding(top = 4.dp)
                .size(width = 22.dp, height = 3.dp)
                .graphicsLayer {
                    alpha = underline
                    scaleX = 0.4f + 0.6f * underline
                }
                .clip(CircleShape)
                .background(Hikari.colors.accent),
        )
    }
}

/**
 * The buttons a page of a switcher puts into the bar above it: «Активность» shows the ones of the page on screen,
 * so the buttons change with the page instead of taking a line of their own.
 */
@Stable
class HeaderSlot {
    var actions: (@Composable RowScope.() -> Unit)? by mutableStateOf(null)
}

/** A quiet line under the page titles when the buttons are up in the bar: what the page shows. */
@Composable
fun PageSubtitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
    )
}

/** Under the page titles: what the page shows on the left, its buttons on the right; always one height. */
@Composable
fun PageToolbar(subtitle: String?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(start = 20.dp, end = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            subtitle.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}
