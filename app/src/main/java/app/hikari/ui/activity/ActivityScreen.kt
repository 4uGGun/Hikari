package app.hikari.ui.activity

import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import app.hikari.ui.components.HeaderSlot
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.ui.components.LocalPageSwipe
import app.hikari.ui.components.PagesHeader
import app.hikari.ui.components.pagesTake
import app.hikari.ui.history.HistoryScreen
import app.hikari.ui.updates.UpdatesScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A page of «Активность» asked for from outside: a notification about new episodes opens «Новое». */
object ActivityPage {
    const val NEW = 0
    const val HISTORY = 1

    internal val requested = MutableStateFlow<Int?>(null)

    fun open(page: Int) {
        requested.value = page
    }
}

/** The page «Активность» opens on: «Новое» while there are unseen episodes, else the one left last. */
internal fun startPage(unseen: Int, last: Int): Int = if (unseen > 0) ActivityPage.NEW else last.coerceIn(ActivityPage.NEW, ActivityPage.HISTORY)

/** The switcher title of «Новое»: the count while they are not looked at. */
internal fun newPageTitle(unseen: Int, page: Int): String =
    if (unseen > 0 && page != ActivityPage.NEW) "Новое · " + (if (unseen > 99) "99+" else unseen.toString()) else "Новое"

/** «Активность»: new episodes of the library and the watch history, swiped sideways like «Главная | Источники». */
@Composable
fun ActivityScreen(onOpenAnime: (Long) -> Unit, onOpenFavorites: () -> Unit) {
    val c = LocalContext.current.container
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val unseen by remember(settings.updatesSeenAt) {
        c.library.episodeDao.observeUpdatesCount(settings.updatesSeenAt)
    }.collectAsStateWithLifecycle(initialValue = 0)
    val pager = rememberPagerState(initialPage = c.settings.current.activityPage.coerceIn(ActivityPage.NEW, ActivityPage.HISTORY)) { 2 }
    val scope = rememberCoroutineScope()
    // The page is remembered only when it was picked by hand, not when it opened by itself on new episodes.
    var picked by remember { mutableStateOf(false) }
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) picked = true }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { p ->
            if (picked) c.settings.setActivityPage(p)
            picked = false
        }
    }
    // Decided once per visit of the screen, not on every new episode found while it is open.
    var decided by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (decided) return@LaunchedEffect
        decided = true
        val count = c.library.episodeDao.observeUpdatesCount(c.settings.current.updatesSeenAt).first()
        val start = startPage(count, pager.currentPage)
        if (start != pager.currentPage) pager.scrollToPage(start)
    }
    val requested by ActivityPage.requested.collectAsStateWithLifecycle()
    LaunchedEffect(requested) {
        val r = requested ?: return@LaunchedEffect
        decided = true
        scope.launch { pager.animateScrollToPage(r.coerceIn(ActivityPage.NEW, ActivityPage.HISTORY)) }
        ActivityPage.requested.value = null
    }
    val takes: (Float) -> Boolean = remember(pager) { { over -> pagesTake(over, pager.canScrollForward, pager.canScrollBackward) } }
    // Each page puts its buttons up here; the bar shows the ones of the page on screen.
    val slots = remember { listOf(HeaderSlot(), HeaderSlot()) }
    Column(Modifier.fillMaxSize()) {
        // The switch stays in place; only what is under it slides — nothing jumps when the page changes.
        PagesHeader(
            titles = listOf(newPageTitle(unseen, pager.currentPage), "История"),
            selected = pager.currentPage,
            onSelect = { i ->
                picked = true
                scope.launch { pager.animateScrollToPage(i) }
            },
        ) {
            AnimatedContent(
                pager.currentPage,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "activityActions",
            ) { p ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    slots[p].actions?.invoke(this)
                }
            }
        }
        CompositionLocalProvider(LocalPageSwipe provides takes) {
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
                beyondViewportPageCount = 1,
                key = { it },
            ) { p ->
                if (p == ActivityPage.NEW) {
                    UpdatesScreen(
                        onOpenAnime = onOpenAnime,
                        onOpenFavorites = onOpenFavorites,
                        onBack = null,
                        compact = true,
                        active = pager.settledPage == ActivityPage.NEW,
                        cardSwipesEnabled = settings.activityCardSwipes,
                        headerSlot = slots[ActivityPage.NEW],
                    )
                } else {
                    HistoryScreen(
                        onOpenAnime = onOpenAnime,
                        compact = true,
                        active = pager.settledPage == ActivityPage.HISTORY,
                        cardSwipesEnabled = settings.activityCardSwipes,
                        headerSlot = slots[ActivityPage.HISTORY],
                    )
                }
            }
        }
    }
}
