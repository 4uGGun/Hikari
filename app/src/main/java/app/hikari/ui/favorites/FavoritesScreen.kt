package app.hikari.ui.favorites

import app.hikari.ui.components.FilterSortButton
import app.hikari.ui.components.HeaderSearchButton
import app.hikari.ui.components.SheetChoice
import app.hikari.ui.components.ActiveFilters
import app.hikari.ui.components.activeCount
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.container
import app.hikari.data.LibrarySort
import app.hikari.data.db.LibraryItem
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PosterCard
import app.hikari.ui.components.PosterPlaceholder
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.components.bleed
import app.hikari.ui.search.SearchField
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.episodesCount
import app.hikari.util.plural
import kotlinx.coroutines.launch
import app.hikari.ui.theme.gridEdge
import app.hikari.ui.theme.gridGapX
import app.hikari.ui.theme.gridGapY
import app.hikari.ui.theme.posterCells
import app.hikari.catalog.formatScore
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.snapshotFlow

@Composable
fun FavoritesScreen(onOpenAnime: (Long) -> Unit, onOpenHome: () -> Unit, onEditLists: () -> Unit = {}) {
    val context = LocalContext.current
    val vm: FavoritesViewModel = viewModel { FavoritesViewModel(context.container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val myScores by vm.myScores.collectAsStateWithLifecycle()
    val appSettings by context.container.settings.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val selectedIds = remember { mutableStateListOf<Long>() }
    var movingItems by remember { mutableStateOf<List<LibraryItem>?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    LaunchedEffect(state.list, state.filter, state.query) { selectedIds.clear() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    FavoritesContent(
        state = state,
        libraryTabSwipes = appSettings.libraryTabSwipes,
        libraryShowProgress = appSettings.libraryShowProgress,
        myScores = myScores,
        onOpenAnime = onOpenAnime,
        onOpenHome = onOpenHome,
        onUpdate = vm::updateLibrary,
        onFilter = vm::setFilter,
        onSort = vm::setSort,
        onList = vm::setList,
        onEditLists = onEditLists,
        selectedIds = selectedIds.toSet(),
        onToggleSelected = { item ->
            if (item.anime.id in selectedIds) selectedIds.remove(item.anime.id) else selectedIds.add(item.anime.id)
        },
        onClearSelection = { selectedIds.clear() },
        onMoveSelected = { movingItems = state.items.filter { it.anime.id in selectedIds } },
        onRemoveSelected = { confirmRemove = true },
        onQuery = vm::setQuery,
        onHideTab = { tab ->
            vm.setTabHidden(tab.key, true)
            scope.launch {
                val result = snackbar.showSnackbar(
                    "Вкладка «" + tab.name + "» скрыта",
                    actionLabel = "Вернуть",
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) vm.setTabHidden(tab.key, false)
            }
        },
    )
    movingItems?.let { items ->
        ListPickerDialog(
            title = "Переложить " + plural(items.size, "тайтл", "тайтла", "тайтлов"),
            categories = state.categories,
            current = items.mapNotNull { state.listOf[it.anime.id] }.distinct().singleOrNull(),
            synced = state.shikimori,
            onPick = { id ->
                movingItems = null
                vm.moveMany(items.map { it.anime.id }, id)
                selectedIds.clear()
            },
            onCreate = { name -> vm.createList(name) },
            onDismiss = { movingItems = null },
        )
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Убрать из библиотеки?") },
            text = { Text("Будет убрано ${plural(selectedIds.size, "тайтл", "тайтла", "тайтлов")}.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    vm.removeMany(state.items.filter { it.anime.id in selectedIds }.map { it.anime.id })
                    selectedIds.clear()
                }) { Text("Убрать") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Отмена") } },
        )
    }
}

@Composable
fun FavoritesContent(
    state: FavoritesState,
    onOpenAnime: (Long) -> Unit,
    onOpenHome: () -> Unit,
    onUpdate: () -> Unit,
    onFilter: (LibraryFilter) -> Unit,
    onSort: (LibrarySort) -> Unit,
    onList: (Long) -> Unit = {},
    onEditLists: () -> Unit = {},
    selectedIds: Set<Long> = emptySet(),
    onToggleSelected: (LibraryItem) -> Unit = {},
    onClearSelection: () -> Unit = {},
    onMoveSelected: () -> Unit = {},
    onRemoveSelected: () -> Unit = {},
    onQuery: (String) -> Unit = {},
    onHideTab: (ListTab) -> Unit = {},
    /** animeId → the own score: an accent star in the corner of the poster. */
    myScores: Map<Long, Int> = emptyMap(),
    libraryTabSwipes: Boolean = true,
    libraryShowProgress: Boolean = false,
) {
    val bottom = LocalBottomBarPadding.current
    val keyboard = LocalSoftwareKeyboardController.current
    val pagerScope = rememberCoroutineScope()
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // Typed text keeps the field open: the query lives in the view model and outlives the screen.
    val searching = searchOpen || state.query.isNotEmpty()
    val closeSearch: () -> Unit = {
        searchOpen = false
        keyboard?.hide()
        onQuery("")
    }
    val selectionActive = selectedIds.isNotEmpty()
    BackHandler(enabled = selectionActive || searching, onBack = { if (selectionActive) onClearSelection() else closeSearch() })
    val libraryFilters = listOf(
        SheetChoice(
            "Серии",
            LibraryFilter.entries.map { if (it == LibraryFilter.ALL) "Все" else it.title },
            selected = state.filter.ordinal,
            onSelect = { onFilter(LibraryFilter.entries[it]) },
        ),
    )
    val librarySorts = listOf(
        SheetChoice("", LibrarySort.entries.map { it.title }, selected = state.sort.ordinal, onSelect = { onSort(LibrarySort.entries[it]) }),
    )
    @Composable
    fun HeaderActions() {
        if (selectionActive) {
            GlassIconButton(Icons.Rounded.FolderOpen, "Переложить выбранное", onMoveSelected, size = 42.dp)
            GlassIconButton(Icons.Rounded.DeleteOutline, "Убрать выбранное из библиотеки", onRemoveSelected, tint = MaterialTheme.colorScheme.error, size = 42.dp)
            GlassIconButton(Icons.Rounded.Close, "Снять выделение", onClearSelection, size = 42.dp)
        } else {
            if (state.total > 0) {
                Box(contentAlignment = Alignment.Center) {
                    GlassIconButton(Icons.Rounded.Refresh, if (state.shikimori) "Проверить новые серии и синхронизировать списки" else "Проверить новые серии", onUpdate, size = 42.dp)
                    if (state.updating) CircularProgressIndicator(progress = { state.updateProgress }, modifier = Modifier.size(42.dp), strokeWidth = 3.dp, color = Hikari.colors.accent, trackColor = Color.Transparent)
                    else if (state.syncing) CircularProgressIndicator(modifier = Modifier.size(42.dp), strokeWidth = 3.dp, color = Hikari.colors.accent, trackColor = Color.Transparent)
                }
                FilterSortButton(libraryFilters, librarySorts)
                HeaderSearchButton(searching, onClick = { if (searching) closeSearch() else searchOpen = true })
            }
            GlassIconButton(Icons.Rounded.Tune, "Настроить библиотеку", onEditLists, size = 42.dp)
        }
    }

    val headerSubtitle = when {
        selectionActive -> "Долгое нажатие или касание — выбрать тайтл"
        state.total == 0 -> null
        state.query.isNotBlank() -> "Найдено: " + plural(state.items.size, "тайтл", "тайтла", "тайтлов")
        else -> listOfNotNull(plural(state.total, "тайтл", "тайтла", "тайтлов"), state.filter.takeIf { it != LibraryFilter.ALL }?.title?.lowercase()).joinToString(" · ")
    }

    @Composable
    fun LibraryGrid(pageItems: List<LibraryItem>, includeHeader: Boolean, pageTab: ListTab? = null) {
        LazyVerticalGrid(
            columns = posterCells(108),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = gridEdge(), top = if (includeHeader) 0.dp else 16.dp, end = gridEdge(), bottom = bottom),
            horizontalArrangement = Arrangement.spacedBy(gridGapX()),
            verticalArrangement = Arrangement.spacedBy(gridGapY()),
        ) {
            if (includeHeader) {
                fullWidth("header") { ScreenHeader(if (selectionActive) "Выбрано: ${selectedIds.size}" else "Библиотека", subtitle = headerSubtitle, modifier = Modifier.bleed(gridEdge()), actions = { HeaderActions() }) }
            }
            if (includeHeader && state.total > 0 && !searching && libraryFilters.activeCount() > 0) {
                fullWidth("active_filters") { ActiveFilters(libraryFilters, Modifier.bleed(gridEdge())) }
            }
            when {
                state.loading -> items(9, key = { "placeholder$it" }) { PosterPlaceholder() }
                state.total == 0 -> fullWidth("empty") {
                    EmptyState(Icons.Rounded.StarBorder, "Здесь пока пусто", if (state.shikimori) "Нажмите на звёздочку на странице аниме и выберите список. Списки с Shikimori.rip подтянутся сами." else "Нажмите на звёздочку на странице аниме — тайтл появится здесь, а новые серии можно будет проверить одной кнопкой.", actionLabel = "Открыть главную", onAction = onOpenHome)
                }
                else -> {
                    if (includeHeader && searching) fullWidth("search") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SearchField(value = state.query, onValueChange = onQuery, onSearch = { keyboard?.hide() }, placeholder = "Название тайтла", modifier = Modifier.weight(1f), autoFocus = state.query.isEmpty())
                            TextButton(onClick = closeSearch) { Text("Отмена") }
                        }
                    }
                    if (pageItems.isEmpty()) fullWidth("filteredEmpty") {
                        Text(when {
                            state.query.isNotBlank() && state.filter != LibraryFilter.ALL -> "Ничего не нашлось — попробуйте снять фильтр «${state.filter.title}»"
                            state.query.isNotBlank() -> "Ничего не нашлось"
                            state.filter != LibraryFilter.ALL -> "Под этот фильтр ничего не подходит"
                            else -> "В этом списке пока пусто. Удерживайте постер, чтобы переложить тайтл сюда."
                        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
                    }
                    items(pageItems, key = { it.anime.id }) { item ->
                        val selected = item.anime.id in selectedIds
                        Box {
                            PosterCard(title = item.anime.title, cover = item.anime.thumbnailUrl, sourceId = item.anime.source, onClick = { if (selectionActive) onToggleSelected(item) else onOpenAnime(item.anime.id) }, badge = item.unseen.takeIf { it > 0 && item.lastWatched > 0 }?.let { "+$it" }, subtitle = if (item.total > 0) { if (libraryShowProgress) "${(item.total - item.unseen).coerceIn(0, item.total)} / ${item.total}" else episodesCount(item.total) } else null, onLongClick = { onToggleSelected(item) }, score = if (state.sort == LibrarySort.SCORE) formatScore(state.scores[item.anime.id]) else null, myScore = myScores[item.anime.id])
                            if (selected) {
                                Box(Modifier.matchParentSize().border(BorderStroke(2.dp, Hikari.colors.accent), RoundedCornerShape(12.dp)))
                                Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape).background(Hikari.colors.accent), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Check, "Выбрано", tint = Color.White, modifier = Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }

    val paged = !searching && state.total > 0 && state.tabs.isNotEmpty()
    if (paged) {
        val pager = rememberPagerState(initialPage = state.tabs.indexOfFirst { it.id == state.list }.coerceAtLeast(0)) { state.tabs.size }
        LaunchedEffect(state.tabs, state.list) {
            val selectedPage = state.tabs.indexOfFirst { it.id == state.list }.coerceAtLeast(0)
            if (pager.currentPage != selectedPage) pager.scrollToPage(selectedPage)
        }
        LaunchedEffect(pager, state.tabs) {
            snapshotFlow { pager.settledPage }.collect { index -> state.tabs.getOrNull(index)?.let { if (it.id != state.list) onList(it.id) } }
        }
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(if (selectionActive) "Выбрано: ${selectedIds.size}" else "Библиотека", subtitle = headerSubtitle, actions = { HeaderActions() })
            // Keep the library's original rounded list chips. The pager below is still the
            // source of truth for horizontal swipes; tapping a chip only animates to a page.
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = gridEdge()),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(state.tabs, key = { it.id }) { tab ->
                    val index = state.tabs.indexOf(tab)
                    TabPill(
                        tab = tab,
                        selected = pager.currentPage == index,
                        canHide = state.tabs.size > 1,
                        onClick = { pagerScope.launch { pager.animateScrollToPage(index) } },
                        onHide = { onHideTab(tab) },
                        onEdit = onEditLists,
                    )
                }
            }
            if (libraryFilters.activeCount() > 0) ActiveFilters(libraryFilters, Modifier.padding(bottom = 4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize().padding(top = 6.dp),
                    userScrollEnabled = libraryTabSwipes && !selectionActive,
                    beyondViewportPageCount = 1,
                    pageSpacing = gridGapX(),
                ) { index ->
                    val tab = state.tabs[index]
                    LibraryGrid(state.itemsByTab[tab.id] ?: if (tab.id == state.list) state.items else emptyList(), includeHeader = false, pageTab = tab)
                }
                val background = MaterialTheme.colorScheme.background
                Box(
                    Modifier.align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(20.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to background,
                                0.48f to background.copy(alpha = 0.78f),
                                1f to background.copy(alpha = 0f),
                            ),
                        ),
                )
            }
        }
    } else {
        LibraryGrid(state.items, includeHeader = true)
    }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

/** A tab; a long press offers to hide it (it comes back in «Настроить»). */
@Composable
private fun TabPill(
    tab: ListTab,
    selected: Boolean,
    canHide: Boolean,
    onClick: () -> Unit,
    onHide: () -> Unit,
    onEdit: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Pill(tab.name + " · " + tab.count, selected = selected, onClick = onClick, onLongClick = { menu = true })
        DropdownMenu(menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(corner(16))) {
            DropdownMenuItem(
                text = { Text("Скрыть вкладку") },
                leadingIcon = { Icon(Icons.Rounded.VisibilityOff, contentDescription = null) },
                enabled = canHide,
                onClick = {
                    menu = false
                    onHide()
                },
            )
            DropdownMenuItem(
                text = { Text("Настроить вкладки") },
                leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                onClick = {
                    menu = false
                    onEdit()
                },
            )
        }
    }
}

