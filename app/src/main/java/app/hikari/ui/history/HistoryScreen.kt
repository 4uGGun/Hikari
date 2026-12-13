package app.hikari.ui.history

import androidx.compose.runtime.SideEffect
import app.hikari.ui.components.PageSubtitle
import app.hikari.ui.components.HeaderSlot
import app.hikari.ui.components.PageToolbar
import androidx.compose.foundation.layout.RowScope
import app.hikari.ui.components.SwipeFavorite
import app.hikari.ui.components.SwipeDelete
import app.hikari.ui.components.SwipeActions
import app.hikari.ui.components.SwipeAction
import androidx.compose.material.icons.rounded.Delete
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import app.hikari.data.HistorySort
import app.hikari.ui.components.FilterSortButton
import app.hikari.ui.components.HeaderSearchButton
import app.hikari.ui.components.SheetChoice
import app.hikari.ui.components.ActiveFilters
import app.hikari.ui.components.activeCount
import app.hikari.ui.components.resetAll
import app.hikari.ui.search.SearchField
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hikari.catalog.Shikimori
import app.hikari.container
import app.hikari.data.HistoryTitle
import app.hikari.data.continueTarget
import app.hikari.data.observeHistoryTitles
import app.hikari.source.SourceManager
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.components.topScrollGradient
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.player.PlayerActivity
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.clockTime
import app.hikari.util.plural
import app.hikari.util.relativeDay
import app.hikari.util.remainingText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.hikari.ui.favorites.ListPickerDialog

@Composable
fun HistoryScreen(
    onOpenAnime: (Long) -> Unit,
    title: String = "История",
    top: @Composable () -> Unit = {},
    /** A page of «Активность»: the titles are above it, here only the line with the buttons. */
    compact: Boolean = false,
    /** The page is the one on screen (the back button closes its search only then). */
    active: Boolean = true,
    /** Whether the card's swipe shortcuts are available; long-press and menu actions stay available. */
    cardSwipesEnabled: Boolean = true,
    headerSlot: HeaderSlot? = null,
) {
    val context = LocalContext.current
    val c = context.container
    val history by remember { c.library.observeHistoryTitles() }.collectAsStateWithLifecycle(initialValue = null)
    val sources by c.sources.entries.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }
    var addingTo by remember { mutableStateOf<HistoryTitle?>(null) }
    var addingMany by remember { mutableStateOf<List<HistoryTitle>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var progress by rememberSaveable { mutableStateOf(HistoryProgress.ALL) }
    var library by rememberSaveable { mutableStateOf(HistoryLibrary.ALL) }
    var period by rememberSaveable { mutableStateOf(HistoryPeriod.ALL) }
    val lists by remember { c.library.categoryDao.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val shikimoriUser by c.shikimoriAccount.user.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { c.library.ensureCategories() }
    // Titles watched straight from a source are looked up in Shikimori, so each one shows up once.
    LaunchedEffect(history) {
        history.orEmpty().asSequence()
            .filter { it.coverSource != Shikimori.SOURCE_ID }
            .take(30)
            .forEach { t -> t.entryIds.forEach(c.catalogLinker::ensure) }
    }
    HistoryContent(
        items = history,
        sourceName = { id -> sources[id]?.let { SourceManager.displayName(it.source) } },
        markPercent = settings.markSeenPercent / 100f,
        query = query,
        onQuery = { query = it },
        progress = progress,
        onProgress = { progress = it },
        library = library,
        onLibrary = { library = it },
        period = period,
        onPeriod = { period = it },
        sort = settings.historySort,
        onSort = { c.settings.setHistorySort(it) },
        title = title,
        top = top,
        compact = compact,
        headerSlot = headerSlot,
        active = active,
        onContinue = { title ->
            scope.launch {
                val target = withContext(Dispatchers.IO) { c.library.continueTarget(title, c.settings.current.markSeenPercent / 100f) }
                if (target != null) {
                    context.startActivity(PlayerActivity.intent(context, target.animeId, target.id))
                } else {
                    onOpenAnime(title.ownerId)
                    snackbar.showSnackbar("Все серии после этой просмотрены")
                }
            }
        },
        onOpenAnime = { onOpenAnime(it.ownerId) },
        onRemove = { title ->
            scope.launch {
                val dao = c.library.episodeDao
                // Remember when each episode was watched, so «Вернуть» can put the title back where it was.
                val watchedAt = withContext(Dispatchers.IO) {
                    title.entryIds.flatMap { dao.forAnime(it) }
                        .filter { it.lastWatchedAt > 0 }
                        .associate { it.id to it.lastWatchedAt }
                }
                dao.removeEntriesFromHistory(title.entryIds)
                val result = snackbar.showSnackbar(
                    "«${title.title}» убран из истории",
                    actionLabel = "Вернуть",
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed && watchedAt.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        val episodes = title.entryIds.flatMap { dao.forAnime(it) }.filter { it.id in watchedAt }
                        dao.updateAll(episodes.map { it.copy(lastWatchedAt = maxOf(it.lastWatchedAt, watchedAt.getValue(it.id))) })
                    }
                }
            }
        },
        onToggleFavorite = { title ->
            if (title.favorite) {
                scope.launch {
                    withContext(Dispatchers.IO) { c.listSync.unfavorite(title.ownerId) }
                    snackbar.showSnackbar("«" + title.title + "» убран из библиотеки")
                }
            } else {
                addingTo = title
            }
        },
        onSetSeen = { title, seen ->
            scope.launch {
                withContext(Dispatchers.IO) { c.library.setSeen(listOf(title.last.id), seen) }
                snackbar.showSnackbar(
                    if (seen) "${title.title}: серия отмечена просмотренной" else "${title.title}: отметка снята",
                )
            }
        },
        onResetProgress = { title ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    val episode = c.library.episodeDao.get(title.last.id) ?: return@withContext
                    c.library.episodeDao.updateProgress(
                        id = episode.id,
                        positionMs = 0,
                        durationMs = episode.durationMs,
                        watchedAt = System.currentTimeMillis(),
                        seen = false,
                    )
                }
                snackbar.showSnackbar("${title.title}: прогресс серии сброшен")
            }
        },
        onClearAll = { confirmClear = true },
        onRemoveSelected = { selected ->
            scope.launch {
                val dao = c.library.episodeDao
                val entryIds = selected.flatMap { it.entryIds }.distinct()
                val watchedAt = withContext(Dispatchers.IO) {
                    entryIds.flatMap { dao.forAnime(it) }
                        .filter { it.lastWatchedAt > 0 }
                        .associate { it.id to it.lastWatchedAt }
                }
                withContext(Dispatchers.IO) { dao.removeEntriesFromHistory(entryIds) }
                val result = snackbar.showSnackbar(
                    "Убрано из истории: ${selected.size}",
                    actionLabel = "Вернуть",
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed && watchedAt.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        val episodes = entryIds.flatMap { dao.forAnime(it) }.filter { it.id in watchedAt }
                        dao.updateAll(episodes.map { it.copy(lastWatchedAt = maxOf(it.lastWatchedAt, watchedAt.getValue(it.id))) })
                    }
                }
            }
        },
        onAddSelected = { selected -> addingMany = selected },
        cardSwipesEnabled = cardSwipesEnabled,
    )
    addingTo?.let { title ->
        ListPickerDialog(
            title = "Куда добавить «" + title.title + "»?",
            categories = lists,
            current = null,
            synced = shikimoriUser != null,
            onPick = { id ->
                addingTo = null
                scope.launch {
                    val name = withContext(Dispatchers.IO) {
                        // A Shikimori page opens in the source it was watched in last.
                        val owner = c.library.animeDao.get(title.ownerId)
                        if (owner?.source == Shikimori.SOURCE_ID && owner.linkedAnimeId != title.last.animeId) {
                            c.library.link(title.ownerId, title.last.animeId)
                        }
                        c.listSync.putInList(title.ownerId, id)
                        c.library.categoryDao.get(id)?.name
                    }
                    snackbar.showSnackbar("«" + title.title + "» — " + (name?.let { "в «" + it + "»" } ?: "в библиотеке"))
                }
            },
            onCreate = { name -> c.listSync.createList(name) },
            onDismiss = { addingTo = null },
        )
    }
    addingMany?.let { titles ->
        ListPickerDialog(
            title = "Добавить в библиотеку (${titles.size})",
            categories = lists,
            current = null,
            synced = shikimoriUser != null,
            onPick = { id ->
                addingMany = null
                scope.launch {
                    val name = withContext(Dispatchers.IO) {
                        titles.forEach { title ->
                            val owner = c.library.animeDao.get(title.ownerId)
                            if (owner?.source == Shikimori.SOURCE_ID && owner.linkedAnimeId != title.last.animeId) {
                                c.library.link(title.ownerId, title.last.animeId)
                            }
                            c.listSync.putInList(title.ownerId, id)
                        }
                        c.library.categoryDao.get(id)?.name
                    }
                    snackbar.showSnackbar("Добавлено в ${name?.let { "«$it»" } ?: "библиотеку"}: ${titles.size}")
                }
            },
            onCreate = { name -> c.listSync.createList(name) },
            onDismiss = { addingMany = null },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить историю?") },
            text = { Text("Прогресс просмотра серий сохранится, исчезнет только список истории.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { c.library.episodeDao.clearHistory() }
                    confirmClear = false
                }) { Text("Очистить") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } },
        )
    }
}

@Composable
fun HistoryContent(
    items: List<HistoryTitle>?,
    sourceName: (Long) -> String?,
    onContinue: (HistoryTitle) -> Unit,
    onOpenAnime: (HistoryTitle) -> Unit,
    onRemove: (HistoryTitle) -> Unit,
    onClearAll: () -> Unit,
    onRemoveSelected: (List<HistoryTitle>) -> Unit = {},
    onAddSelected: (List<HistoryTitle>) -> Unit = {},
    onSetSeen: (HistoryTitle, Boolean) -> Unit = { _, _ -> },
    onResetProgress: (HistoryTitle) -> Unit = {},
    markPercent: Float = 0.9f,
    onToggleFavorite: (HistoryTitle) -> Unit = {},
    query: String = "",
    onQuery: (String) -> Unit = {},
    progress: HistoryProgress = HistoryProgress.ALL,
    onProgress: (HistoryProgress) -> Unit = {},
    library: HistoryLibrary = HistoryLibrary.ALL,
    onLibrary: (HistoryLibrary) -> Unit = {},
    period: HistoryPeriod = HistoryPeriod.ALL,
    onPeriod: (HistoryPeriod) -> Unit = {},
    sort: HistorySort = HistorySort.RECENT,
    onSort: (HistorySort) -> Unit = {},
    title: String = "История",
    /** Under the header: the page switcher of «Активность». */
    top: @Composable () -> Unit = {},
    compact: Boolean = false,
    active: Boolean = true,
    cardSwipesEnabled: Boolean = true,
    /** «Активность»: the buttons go up into its bar. */
    headerSlot: HeaderSlot? = null,
) {
    val bottom = LocalBottomBarPadding.current
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    var selectedIds by rememberSaveable { mutableStateOf(emptySet<Long>()) }
    val selectionMode = selectedIds.isNotEmpty()
    val selected = remember(items, selectedIds) { items.orEmpty().filter { it.ownerId in selectedIds } }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searching = searchOpen || query.isNotEmpty()
    val closeSearch: () -> Unit = {
        searchOpen = false
        onQuery("")
        keyboard?.hide()
    }
    BackHandler(
        enabled = (searching || selectionMode) && active,
        onBack = { if (selectionMode) selectedIds = emptySet() else closeSearch() },
    )
    val all = items.orEmpty()
    val shown = remember(items, query, progress, library, period, sort, markPercent) {
        all.historyShown(query, progress, library, period, sort, markPercent)
    }
    val filters = listOf(
        SheetChoice("Просмотр", HistoryProgress.entries.map { it.title }, progress.ordinal, { onProgress(HistoryProgress.entries[it]) }),
        SheetChoice("Когда смотрели", HistoryPeriod.entries.map { it.title }, period.ordinal, { onPeriod(HistoryPeriod.entries[it]) }),
        SheetChoice("Библиотека", HistoryLibrary.entries.map { it.title }, library.ordinal, { onLibrary(HistoryLibrary.entries[it]) }),
    )
    val sorts = listOf(
        SheetChoice("", HistorySort.entries.map { it.title }, sort.ordinal, { onSort(HistorySort.entries[it]) }),
    )
    val narrowed = filters.activeCount() > 0
    Column(Modifier.fillMaxSize()) {
        val subtitle = when {
                selectionMode -> "Выбрано: ${selected.size}"
                all.isEmpty() -> null
                query.isNotBlank() -> "Найдено: " + plural(shown.size, "тайтл", "тайтла", "тайтлов")
                narrowed -> shown.size.toString() + " из " + plural(all.size, "тайтла", "тайтлов", "тайтлов")
                else -> plural(all.size, "тайтл", "тайтла", "тайтлов")
            }
        val actions: @Composable RowScope.() -> Unit = {
            if (all.isNotEmpty()) {
                if (selectionMode) {
                    GlassIconButton(Icons.Rounded.PlaylistAdd, "В библиотеку", { onAddSelected(selected) }, size = 42.dp)
                    GlassIconButton(Icons.Rounded.DeleteOutline, "Удалить выбранное", {
                        onRemoveSelected(selected)
                        selectedIds = emptySet()
                    }, size = 42.dp)
                    GlassIconButton(Icons.Rounded.Close, "Снять выбор", { selectedIds = emptySet() }, size = 42.dp)
                } else {
                    GlassIconButton(Icons.Rounded.DeleteSweep, "Очистить", onClearAll, size = 42.dp)
                    FilterSortButton(filters, sorts, shownCount = shown.size)
                    HeaderSearchButton(searching, onClick = { if (searching) closeSearch() else searchOpen = true })
                }
            }
        }
        when {
            headerSlot != null -> {
                SideEffect { headerSlot.actions = actions }
                if (subtitle != null) PageSubtitle(subtitle)
            }
            compact -> PageToolbar(subtitle, actions = actions)
            else -> ScreenHeader(title, subtitle = subtitle, actions = actions)
        }
        top()
        if (items != null && items.isEmpty()) {
            EmptyState(Icons.Rounded.History, "История пуста", "Здесь появятся тайтлы, которые вы смотрели.")
            return@Column
        }
        if (searching) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
        if (narrowed) ActiveFilters(filters, Modifier.padding(top = 4.dp, bottom = 8.dp))
        if (items != null && shown.isEmpty()) {
            EmptyState(
                Icons.Rounded.History,
                "Ничего не нашлось",
                if (query.isNotBlank()) "В истории нет тайтла с таким названием." else "Под эти фильтры ничего не подходит.",
                actionLabel = if (narrowed) "Сбросить фильтры" else null,
                onAction = { filters.resetAll() },
            )
            return@Column
        }
        // By time — split by days; by name or progress — one list.
        val groups = remember(shown, sort) {
            if (sort.byDays) shown.groupBy { relativeDay(it.watchedAt) }.toList() else listOf("" to shown)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().topScrollGradient(listState),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            groups.forEach { (day, list) ->
                if (day.isNotEmpty()) {
                    item(key = "d_$day") {
                        Text(
                            day,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                        )
                    }
                }
                items(list, key = { it.ownerId }) { item ->
                    val isSelected = item.ownerId in selectedIds
                    val cardContent: @Composable () -> Unit = {
                        HistoryCard(
                            item, sourceName, item.isUnfinished(markPercent), onContinue, onOpenAnime, onRemove, onToggleFavorite,
                            onSetSeen = onSetSeen,
                            onResetProgress = onResetProgress,
                            selected = isSelected,
                            selectionMode = selectionMode,
                            onToggleSelected = {
                                selectedIds = if (isSelected) selectedIds - item.ownerId else selectedIds + item.ownerId
                            },
                        )
                    }
                    if (selectionMode || !cardSwipesEnabled) {
                        cardContent()
                    } else SwipeActions(
                        enabled = cardSwipesEnabled,
                        start = SwipeAction(
                            if (item.favorite) Icons.Rounded.StarBorder else Icons.Rounded.Star,
                            if (item.favorite) "Из библиотеки" else "В библиотеку",
                            SwipeFavorite,
                        ) { onToggleFavorite(item) },
                        end = SwipeAction(Icons.Rounded.Delete, "Удалить", SwipeDelete) { onRemove(item) },
                    ) {
                        cardContent()
                    }
                }
            }
        }
    }
}

/** "Серия 7 из 12" (and the episode's own name, if it has one), or just the name when it has no number. */
internal fun episodeLine(t: HistoryTitle): String {
    val ep = t.last
    val n = ep.episodeNumber
    val number = if (n >= 0f) (if (n % 1f == 0f) n.toInt().toString() else n.toString()) else null
    val name = ep.name.trim()
    if (number == null) return name
    val head = "Серия $number" + if (t.total > 1) " из ${t.total}" else ""
    return if (isPlainEpisodeName(name, number)) head else "$head · $name"
}

/** «Серия 7», «Episode 07», «7 серия», «Ep. 7», «7»: the name says nothing beyond the number. */
private fun isPlainEpisodeName(name: String, number: String): Boolean {
    val s = name.lowercase().replace(Regex("(?<=\\p{L})\\."), " ").replace(Regex("[\\s#№:_-]+"), " ").trim()
    if (s.isEmpty()) return true
    val n = Regex.escape(number)
    return Regex("^(?:(?:серия|эпизод|episode|ep|e)\\s*)?0*$n(?:\\s*(?:серия|эпизод))?$").matches(s)
}

/**
 * One title in the history. Long-press starts multi-selection; while not selecting, the card opens
 * the title and the ⋮ menu contains the less common actions.
 */
@Composable
private fun HistoryCard(
    item: HistoryTitle,
    sourceName: (Long) -> String?,
    unfinished: Boolean,
    onContinue: (HistoryTitle) -> Unit,
    onOpenAnime: (HistoryTitle) -> Unit,
    onRemove: (HistoryTitle) -> Unit,
    onToggleFavorite: (HistoryTitle) -> Unit,
    onSetSeen: (HistoryTitle, Boolean) -> Unit = { _, _ -> },
    onResetProgress: (HistoryTitle) -> Unit = {},
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onToggleSelected: () -> Unit = {},
) {
    val ep = item.last
    var menu by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(18)))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelected() else onOpenAnime(item) },
                onLongClick = { onToggleSelected() },
            ),
    ) {
        Row(
            Modifier.padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                Icon(
                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (selected) "Выбрано" else "Не выбрано",
                    tint = if (selected) Hikari.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp).size(24.dp),
                )
            }
            HistoryCover(item, unfinished && !selectionMode, onPlay = { if (selectionMode) onToggleSelected() else onContinue(item) })
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(
                    episodeLine(item),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val status = if (ep.seen) "досмотрена" else remainingText(ep.lastPositionMs, ep.durationMs)
                val names = item.sources.mapNotNull(sourceName)
                val where = when {
                    names.isEmpty() -> null
                    names.size == 1 -> names[0]
                    else -> "${names[0]} +${names.size - 1}"
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(status, where, clockTime(item.watchedAt)).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.total > 0) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProgressLine(
                            item.seenProgress,
                            Modifier.weight(1f),
                            height = 4.dp,
                            track = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${item.seen} из ${item.total}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (!selectionMode) Box(Modifier.align(Alignment.Top)) {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        "Действия",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(corner(16))) {
                    // «Следующая серия» only makes sense while the title has episodes left to watch.
                    if (unfinished || item.seen < item.total) {
                        DropdownMenuItem(
                            text = { Text(if (unfinished) "Продолжить" else "Следующая серия") },
                            leadingIcon = { Icon(if (unfinished) Icons.Rounded.PlayArrow else Icons.Rounded.SkipNext, null) },
                            onClick = {
                                menu = false
                                onContinue(item)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (item.favorite) "Убрать из библиотеки" else "В библиотеку") },
                        leadingIcon = {
                            Icon(
                                if (item.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                null,
                                tint = if (item.favorite) Hikari.colors.accent else LocalContentColor.current,
                            )
                        },
                        onClick = {
                            menu = false
                            onToggleFavorite(item)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (ep.seen) "Снять отметку просмотра" else "Отметить просмотренной") },
                        leadingIcon = {
                            Icon(
                                if (ep.seen) Icons.Rounded.RadioButtonUnchecked else Icons.Rounded.CheckCircle,
                                null,
                            )
                        },
                        onClick = {
                            menu = false
                            onSetSeen(item, !ep.seen)
                        },
                    )
                    if (!ep.seen && ep.lastPositionMs > 0) {
                        DropdownMenuItem(
                            text = { Text("Сбросить прогресс") },
                            leadingIcon = { Icon(Icons.Rounded.RestartAlt, null) },
                            onClick = {
                                menu = false
                                onResetProgress(item)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Удалить из истории", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menu = false
                            onRemove(item)
                        },
                    )
                }
            }
        }
    }
}

/** Poster with the episode progress at the bottom, a ★ when the title is a favorite and a big ▶ while there is something to continue. */
@Composable
private fun HistoryCover(item: HistoryTitle, unfinished: Boolean, onPlay: () -> Unit) {
    val ep = item.last
    Box(
        Modifier
            .width(68.dp)
            .height(98.dp)
            .clip(RoundedCornerShape(corner(14)))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (unfinished) Modifier.clickable(onClick = onPlay) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        CoverImage(item.cover, item.coverSource, Modifier.fillMaxSize())
        if (unfinished) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, "Продолжить", tint = Color(0xFF0B0B0C), modifier = Modifier.size(21.dp))
            }
        }
        if (item.favorite) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Star, "В библиотеке", tint = Color.White, modifier = Modifier.size(12.dp))
            }
        }
        if (!ep.seen && ep.progress > 0f) {
            ProgressLine(ep.progress, Modifier.fillMaxWidth().align(Alignment.BottomCenter), height = 3.dp)
        }
    }
}
