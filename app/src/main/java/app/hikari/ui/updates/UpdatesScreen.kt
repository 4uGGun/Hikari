package app.hikari.ui.updates

import app.hikari.ui.search.SearchField
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.SideEffect
import app.hikari.ui.components.activeCount
import app.hikari.ui.components.ActiveFilters
import app.hikari.ui.components.HeaderSearchButton
import app.hikari.ui.components.FilterSortButton
import app.hikari.ui.components.SheetChoice
import app.hikari.ui.components.PageSubtitle
import app.hikari.ui.components.HeaderSlot
import app.hikari.ui.components.PageToolbar
import androidx.compose.foundation.layout.RowScope
import app.hikari.ui.components.SwipePlay
import app.hikari.ui.components.SwipeDone
import app.hikari.ui.components.SwipeActions
import app.hikari.ui.components.SwipeAction
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.container
import app.hikari.data.db.UpdateRow
import app.hikari.source.SourceManager
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.topScrollGradient
import app.hikari.ui.player.PlayerActivity
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.updates.UpdateDay
import app.hikari.updates.UpdateGroup
import app.hikari.updates.groupUpdates
import app.hikari.util.clockTime
import app.hikari.util.relativeDay
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarViewMonth
import androidx.compose.material.icons.rounded.CalendarViewWeek

/** How far back «Уведомления» look. */
private const val UPDATES_DAYS = 60L
private const val UPDATES_LIMIT = 400

@Composable
fun UpdatesScreen(
    onOpenAnime: (Long) -> Unit,
    onOpenFavorites: () -> Unit,
    onBack: (() -> Unit)?,
    title: String = "Новое",
    top: @Composable () -> Unit = {},
    /** A page of «Активность»: the titles are above it, here only the line with the button. */
    compact: Boolean = false,
    /** The page is the one on screen: only then its episodes count as looked at. */
    active: Boolean = true,
    /** Whether the card's swipe shortcuts are available; card taps and other controls stay available. */
    cardSwipesEnabled: Boolean = true,
    /** «Активность»: the buttons go up into its bar. */
    headerSlot: HeaderSlot? = null,
) {
    val context = LocalContext.current
    val c = context.container
    val since = remember { System.currentTimeMillis() - UPDATES_DAYS * 24 * 3600_000L }
    val rows by remember { c.library.episodeDao.observeUpdates(since, UPDATES_LIMIT) }.collectAsStateWithLifecycle(initialValue = null)
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val progress by c.updater.progress.collectAsStateWithLifecycle()
    val sources by c.sources.entries.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val permission = rememberNotificationPermission()
    // What came after the previous visit is marked as new; the tab badge goes away while the screen is open.
    var seenBefore by rememberSaveable { mutableStateOf<Long?>(null) }
    val newest = rows?.firstOrNull()?.episode?.dateFetch
    LaunchedEffect(newest, active) {
        if (!active) return@LaunchedEffect
        if (seenBefore == null) seenBefore = c.settings.current.updatesSeenAt
        c.settings.setUpdatesSeenAt(System.currentTimeMillis())
    }
    // Leaving the page (swiped to «История» or the screen closed) also counts as having looked at it.
    DisposableEffect(active) { onDispose { if (active) c.settings.setUpdatesSeenAt(System.currentTimeMillis()) } }
    // The search by title and «Показывать», as on «История».
    var query by rememberSaveable { mutableStateOf("") }
    var onlyUnseen by rememberSaveable { mutableStateOf(false) }
    val all = remember(rows) { rows?.let { list -> groupUpdates(list) { relativeDay(it) } } }
    val days = remember(all, query, onlyUnseen) { all?.updatesShown(query, onlyUnseen) }
    // The calendar of the sources — the list, the week, the month in turn; asked for only while it is open.
    var calendarMode by rememberSaveable { mutableStateOf(CalendarMode.LIST) }
    val calendarOn = calendarMode != CalendarMode.LIST
    val releases by remember(calendarOn) {
        if (calendarOn) c.library.episodeDao.observeFavoriteReleases() else kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(initialValue = null)
    UpdatesContent(
        calendarMode = calendarMode,
        onCalendar = { calendarMode = calendarMode.next() },
        calendarContent = {
            ReleaseCalendarView(
                rows = releases,
                month = calendarMode == CalendarMode.MONTH,
                sourceName = { id -> sources[id]?.let { SourceManager.displayName(it.source) } },
                onOpen = { onOpenAnime(it.title.ownerId) },
                onPlay = { item ->
                    val ep = item.released.firstOrNull { !it.seen } ?: item.released.firstOrNull() ?: return@ReleaseCalendarView
                    context.startActivity(PlayerActivity.intent(context, ep.animeId, ep.id))
                },
            )
        },
        days = days,
        query = query,
        onQuery = { query = it },
        filters = listOf(
            SheetChoice("Показывать", listOf("Все серии", "Только непросмотренные"), if (onlyUnseen) 1 else 0, { onlyUnseen = it == 1 }),
        ),
        headerSlot = headerSlot,
        active = active,
        sourceName = { id -> sources[id]?.let { SourceManager.displayName(it.source) } },
        newSince = seenBefore ?: Long.MAX_VALUE,
        lastCheck = settings.lastUpdateAt,
        intervalHours = settings.updateIntervalHours,
        progress = progress,
        showPermission = !permission.granted && settings.notifyNewEpisodes && settings.updateIntervalHours > 0,
        onAllowNotifications = permission::request,
        onRefresh = {
            scope.launch {
                val result = c.updater.update()
                snackbar.showSnackbar(result?.message ?: "Проверка уже идёт")
            }
        },
        onOpen = { onOpenAnime(it.ownerId) },
        onPlay = { group ->
            val ep = group.unseen.firstOrNull() ?: group.episodes.first()
            context.startActivity(PlayerActivity.intent(context, ep.animeId, ep.id))
        },
        onOpenFavorites = onOpenFavorites,
        onBack = onBack,
        onMarkSeen = { group ->
            scope.launch {
                c.library.setSeen(group.unseen.map { it.id }, true)
                snackbar.showSnackbar("Отмечено просмотренным")
            }
        },
        onMarkSeenSelected = { groups ->
            scope.launch {
                val episodeIds = groups.flatMap { it.unseen }.map { it.id }.distinct()
                if (episodeIds.isNotEmpty()) c.library.setSeen(episodeIds, true)
                snackbar.showSnackbar("Отмечено просмотренным: ${groups.size}")
            }
        },
        title = title,
        top = top,
        compact = compact,
        cardSwipesEnabled = cardSwipesEnabled,
    )
}

@Composable
fun UpdatesContent(
    days: List<UpdateDay>?,
    sourceName: (Long) -> String?,
    newSince: Long,
    lastCheck: Long,
    intervalHours: Int,
    progress: Float?,
    showPermission: Boolean,
    onAllowNotifications: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (UpdateGroup) -> Unit,
    onPlay: (UpdateGroup) -> Unit,
    onOpenFavorites: () -> Unit,
    onBack: (() -> Unit)? = null,
    /** Whether the episode cards can trigger their swipe shortcuts. */
    cardSwipesEnabled: Boolean = true,
    /** Swipe to the left: the new episodes of the card are marked seen. */
    onMarkSeen: (UpdateGroup) -> Unit = {},
    onMarkSeenSelected: (List<UpdateGroup>) -> Unit = {},
    title: String = "Новое",
    /** Under the header: the page switcher of «Активность». */
    top: @Composable () -> Unit = {},
    compact: Boolean = false,
    query: String = "",
    onQuery: (String) -> Unit = {},
    filters: List<SheetChoice> = emptyList(),
    headerSlot: HeaderSlot? = null,
    active: Boolean = true,
    /** The calendar of the sources (a week or a month) is shown instead of the list; [onCalendar] — its button, null — none. */
    calendarMode: CalendarMode = CalendarMode.LIST,
    onCalendar: (() -> Unit)? = null,
    calendarContent: @Composable () -> Unit = {},
) {
    val calendar = calendarMode != CalendarMode.LIST
    val bottom = LocalBottomBarPadding.current
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    var selectedKeys by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val selectionMode = selectedKeys.isNotEmpty()
    val selected = remember(days, selectedKeys) {
        days.orEmpty().flatMap { it.groups }.filter { it.key in selectedKeys }
    }
    LaunchedEffect(days) {
        val validKeys = days.orEmpty().flatMap { it.groups }.mapTo(HashSet()) { it.key }
        selectedKeys = selectedKeys intersect validKeys
    }
    LaunchedEffect(calendar) { if (calendar) selectedKeys = emptySet() }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searching = searchOpen || query.isNotEmpty()
    val closeSearch: () -> Unit = {
        searchOpen = false
        onQuery("")
        keyboard?.hide()
    }
    BackHandler(
        enabled = (searching || selectionMode) && active,
        onBack = { if (selectionMode) selectedKeys = emptySet() else closeSearch() },
    )
    val subtitle = if (selectionMode) "Выбрано: ${selected.size}" else if (calendar) CALENDAR_SUBTITLE else checkedText(lastCheck, progress)
    Column(Modifier.fillMaxSize()) {
        val actions: @Composable RowScope.() -> Unit = {
            if (selectionMode) {
                GlassIconButton(
                    Icons.Rounded.DoneAll,
                    "Отметить просмотренным",
                    { onMarkSeenSelected(selected) },
                    size = 42.dp,
                )
                GlassIconButton(Icons.Rounded.Close, "Снять выбор", { selectedKeys = emptySet() }, size = 42.dp)
            } else {
            // From the left: the calendar, the check; the filters second from the right, the search the rightmost.
            if (onCalendar != null) {
                GlassIconButton(
                    when (calendarMode) {
                        CalendarMode.LIST -> Icons.Rounded.CalendarMonth
                        CalendarMode.WEEK -> Icons.Rounded.CalendarViewWeek
                        CalendarMode.MONTH -> Icons.Rounded.CalendarViewMonth
                    },
                    when (calendarMode) {
                        CalendarMode.LIST -> "Календарь выхода серий"
                        CalendarMode.WEEK -> "Большой календарь"
                        CalendarMode.MONTH -> "Список новых серий"
                    },
                    {
                        if (searching) closeSearch()
                        onCalendar()
                    },
                    size = 42.dp,
                    highlighted = calendar,
                )
            }
            Box(contentAlignment = Alignment.Center) {
                GlassIconButton(Icons.Rounded.Refresh, "Проверить новые серии", { if (progress == null) onRefresh() }, size = 42.dp)
                if (progress != null) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(42.dp),
                        strokeWidth = 3.dp,
                        color = Hikari.colors.accent,
                        trackColor = Color.Transparent,
                    )
                }
            }
            if (!calendar && filters.isNotEmpty()) FilterSortButton(filters, emptyList(), shownCount = days?.sumOf { it.groups.size } ?: 0)
            if (!calendar) HeaderSearchButton(searching, onClick = { if (searching) closeSearch() else searchOpen = true })
            }
        }
        when {
            headerSlot != null -> {
                SideEffect { headerSlot.actions = actions }
                PageSubtitle(subtitle)
            }
            compact -> PageToolbar(subtitle, actions = actions)
            else -> app.hikari.ui.components.ScreenHeader(title, subtitle = subtitle, onBack = onBack, actions = actions)
        }
        top()
        if (calendar) {
            calendarContent()
            return@Column
        }
        if (searching) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SearchField(
                    value = query,
                    onValueChange = onQuery,
                    onSearch = { keyboard?.hide() },
                    placeholder = "Название тайтла",
                    modifier = Modifier.weight(1f),
                    autoFocus = query.isEmpty(),
                )
                TextButton(onClick = closeSearch) { Text("Отмена") }
            }
        }
        if (filters.activeCount() > 0) ActiveFilters(filters, Modifier.padding(top = 4.dp, bottom = 8.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().topScrollGradient(listState),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom + 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showPermission) {
                item(key = "permission") { PermissionCard(onAllowNotifications) }
            }
            if (days != null && days.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        Icons.Rounded.Notifications,
                        "Новых серий пока нет",
                        buildString {
                            append("Здесь по дням появятся новые серии тайтлов из библиотеки.")
                            append(
                                if (intervalHours > 0) " Приложение проверяет их само раз в $intervalHours ч."
                                else " Автопроверка выключена — её можно включить в настройках.",
                            )
                        },
                        actionLabel = if (progress == null) "Проверить сейчас" else null,
                        onAction = onRefresh,
                        secondaryLabel = "Открыть библиотеку",
                        onSecondary = onOpenFavorites,
                    )
                }
            }
            days.orEmpty().forEach { day ->
                item(key = "d_${day.title}") {
                    Text(
                        day.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                    )
                }
                items(day.groups, key = { it.key }) { group ->
                    val isSelected = group.key in selectedKeys
                    val card: @Composable () -> Unit = {
                        UpdateCard(
                            group,
                            sourceName(group.entrySource),
                            isNew = group.foundAt > newSince,
                            onOpen = onOpen,
                            onPlay = onPlay,
                            selected = isSelected,
                            selectionMode = selectionMode,
                            onToggleSelected = {
                                selectedKeys = if (isSelected) selectedKeys - group.key else selectedKeys + group.key
                            },
                        )
                    }
                    if (selectionMode || !cardSwipesEnabled) {
                        card()
                    } else SwipeActions(
                        enabled = cardSwipesEnabled,
                        start = SwipeAction(Icons.Rounded.PlayArrow, "Смотреть", SwipePlay) { onPlay(group) },
                        end = if (group.unseen.isEmpty()) null else SwipeAction(Icons.Rounded.DoneAll, "Просмотрено", SwipeDone) { onMarkSeen(group) },
                    ) {
                        card()
                    }
                }
            }
        }
    }
}

private const val CALENDAR_SUBTITLE = "Выход серий в ваших источниках"

/** What «Новое» shows: the new episodes, or the release calendar for a week or for a month. */
enum class CalendarMode {
    LIST,
    WEEK,
    MONTH,
    ;

    /** The calendar button goes round: the list → the week → the big calendar → the list. */
    fun next(): CalendarMode = entries[(ordinal + 1) % entries.size]
}

/** «Проверено сегодня в 14:30», «Проверка… 40%», «Ещё не проверялось». */
internal fun checkedText(lastCheck: Long, progress: Float?, now: Long = System.currentTimeMillis()): String = when {
    progress != null -> "Проверка… ${(progress * 100).toInt()}%"
    lastCheck <= 0 -> "Новые серии из библиотеки"
    else -> {
        val day = relativeDay(lastCheck, now)
        val dayText = if (day == "Сегодня" || day == "Вчера") day.lowercase() else day
        "Проверено $dayText в ${clockTime(lastCheck)}"
    }
}

@Composable
private fun PermissionCard(onAllow: () -> Unit) {
    CardSurface(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.NotificationsOff, null, tint = Hikari.colors.accent, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Уведомления выключены", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Разрешите их, чтобы узнавать о новых сериях, даже когда приложение закрыто.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onAllow) { Text("Разрешить", color = Hikari.colors.accent) }
        }
    }
}

@Composable
private fun UpdateCard(
    group: UpdateGroup,
    source: String?,
    isNew: Boolean,
    onOpen: (UpdateGroup) -> Unit,
    onPlay: (UpdateGroup) -> Unit,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onToggleSelected: () -> Unit = {},
) {
    val watched = group.unseen.isEmpty()
    CardSurface(
        Modifier.fillMaxWidth().combinedClickable(
            onClick = { if (selectionMode) onToggleSelected() else onOpen(group) },
            onLongClick = onToggleSelected,
        ),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selectionMode) {
                Icon(
                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (selected) "Выбрано" else "Не выбрано",
                    tint = if (selected) Hikari.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp).size(24.dp),
                )
            }
            Box(Modifier.width(56.dp).height(80.dp).clip(RoundedCornerShape(corner(12)))) {
                CoverImage(group.cover, group.coverSource, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isNew && !watched) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Hikari.colors.accent))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(group.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    group.episodesText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (watched) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(if (watched) "просмотрено" else null, source, clockTime(group.foundAt)).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (selectionMode) {
                // Keep selection taps on the entire card; playback is available after leaving selection mode.
            } else if (watched) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    "Просмотрено",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp).size(24.dp),
                )
            } else {
                GlassIconButton(Icons.Rounded.PlayArrow, "Смотреть", { onPlay(group) }, size = 42.dp, highlighted = true)
            }
        }
    }
}

/** For the screenshot test: rows → days the way the screen does it. */
internal fun previewDays(rows: List<UpdateRow>, now: Long): List<UpdateDay> = groupUpdates(rows) { relativeDay(it, now) }

/** The days with only the titles that match [query] and, with [onlyUnseen], have episodes not watched yet. */
internal fun List<UpdateDay>.updatesShown(query: String, onlyUnseen: Boolean): List<UpdateDay> {
    val q = query.trim()
    if (q.isEmpty() && !onlyUnseen) return this
    return mapNotNull { day ->
        val groups = day.groups.filter { g ->
            (q.isEmpty() || g.title.contains(q, ignoreCase = true)) && (!onlyUnseen || g.unseen.isNotEmpty())
        }
        if (groups.isEmpty()) null else day.copy(groups = groups)
    }
}
