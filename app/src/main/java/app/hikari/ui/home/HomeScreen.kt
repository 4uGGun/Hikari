package app.hikari.ui.home

import app.hikari.data.HomeSection
import app.hikari.ui.components.PagesHeader
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import app.hikari.ui.browse.BrowseScreen
import app.hikari.ui.search.SearchScreen
import app.hikari.ui.search.SearchViewModel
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogGenres
import app.hikari.catalog.CatalogOptions
import app.hikari.catalog.FilterOption
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogOrder
import app.hikari.catalog.Shikimori
import app.hikari.catalog.seasonTitle
import app.hikari.container
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.favorites.rememberCatalogListPicker
import app.hikari.ui.components.ContinueCard
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PosterCard
import app.hikari.ui.components.PosterPlaceholder
import app.hikari.ui.components.SectionHeader
import app.hikari.ui.components.bleed
import app.hikari.ui.player.PlayerActivity
import app.hikari.ui.theme.Hikari
import app.hikari.util.remainingText
import app.hikari.ui.theme.gridEdge
import app.hikari.ui.theme.gridGapX
import app.hikari.ui.theme.gridGapY
import app.hikari.ui.theme.posterCells
import app.hikari.catalog.formatScore
import app.hikari.data.FilterPlacement
import app.hikari.data.FabCorner
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.MutableState

/** The pages of the home screen, switched at the top. */
internal enum class HomePage(val title: String) { FEED("Главная"), SOURCES("Источники") }

@Composable
fun HomeScreen(
    onOpenAnime: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSource: (Long, Boolean) -> Unit = { _, _ -> },
    onOpenSourceSearch: (Long, String) -> Unit = { _, _ -> },
    onOpenExtension: (String) -> Unit = {},
    onOpenRepos: () -> Unit = {},
    onOpenModuleLibrary: (String) -> Unit = {},
    onOpenHikariDetails: (Long) -> Unit = {},
    onOpenSoraDetails: (Long) -> Unit = {},
) {
    val context = LocalContext.current
    val vm: HomeViewModel = viewModel { HomeViewModel(context.container) }
    val searchVm: SearchViewModel = viewModel(key = "homeSearch") { SearchViewModel(context.container, null) }
    val state by vm.state.collectAsStateWithLifecycle()
    val appSettings by context.container.settings.state.collectAsStateWithLifecycle()
    val shikimoriUser by context.container.shikimoriAccount.user.collectAsStateWithLifecycle()
    val chooseList = rememberCatalogListPicker(context.container.library, context.container.listSync, shikimoriUser != null)
    val snackbar = LocalSnackbar.current
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val pager = rememberPagerState(pageCount = { HomePage.entries.size })
    val page = HomePage.entries[pager.currentPage.coerceIn(0, HomePage.entries.lastIndex)]
    val scope = rememberCoroutineScope()
    fun showPage(p: HomePage) {
        scope.launch { pager.animateScrollToPage(p.ordinal) }
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val filterSheet = rememberSaveable { mutableStateOf(false) }
    val repo = context.container.settings
    fun openSearch() {
        // From «Источники» the search starts in the sources.
        searchVm.reset(inSources = if (page == HomePage.SOURCES) true else null)
        searching = true
    }
    fun closeSearch() {
        searching = false
        searchVm.reset()
    }
    BackHandler(enabled = searching) { closeSearch() }
    BackHandler(enabled = !searching && page == HomePage.SOURCES) { showPage(HomePage.FEED) }

    AnimatedContent(
        targetState = searching,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
        label = "homeSearch",
    ) { inSearch ->
        if (inSearch) {
            SearchScreen(
                vm = searchVm,
                autoFocusEmpty = true,
                onOpenAnime = onOpenAnime,
                onOpenSource = onOpenSourceSearch,
                onOpenSources = {
                    closeSearch()
                    scope.launch { pager.scrollToPage(HomePage.SOURCES.ordinal) }
                },
                onBack = ::closeSearch,
            )
        } else {
            Column(Modifier.fillMaxSize()) {
                HomeTopBar(
                    page = page,
                    onPage = ::showPage,
                    onSearch = ::openSearch,
                    filterCount = state.filter.activeCount.takeIf { appSettings.filterPlacement == FilterPlacement.TOP && page == HomePage.FEED },
                    onFilters = { filterSheet.value = true },
                )
                // The posters fade out under the bar as they scroll up, instead of being cut by a line.
                val scrolled by remember { derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0 } }
                val fade by animateFloatAsState(if (scrolled && page == HomePage.FEED) 1f else 0f, tween(220), label = "homeFade")
                val background = MaterialTheme.colorScheme.background
                HorizontalPager(
                    state = pager,
                    modifier = Modifier
                        .weight(1f)
                        .drawWithContent {
                            drawContent()
                            if (fade > 0f) {
                                drawRect(
                                    Brush.verticalGradient(listOf(background.copy(alpha = fade), background.copy(alpha = 0f)), endY = 28.dp.toPx()),
                                    size = Size(size.width, 28.dp.toPx()),
                                )
                            }
                        },
                    beyondViewportPageCount = 1,
                    key = { it },
                ) { index ->
                    when (HomePage.entries[index]) {
                        HomePage.FEED -> HomeContent(
                            state = state,
                            onOpen = { item -> vm.open(item, onOpenAnime) },
                            onChooseList = chooseList,
                            onOpenAnime = onOpenAnime,
                            onPlay = { item -> context.startActivity(PlayerActivity.intent(context, item.animeId, item.episodeId)) },
                            onListing = vm::setListing,
                            onFilter = vm::setFilter,
                            onLoadMore = vm::loadMore,
                            onRetry = vm::retry,
                            onOpenSettings = onOpenSettings,
                            gridState = gridState,
                            sections = appSettings.homeSections,
                            filters = appSettings.filterPlacement,
                            filterCorner = appSettings.filterCorner,
                            onFilterCorner = { repo.setFilterCorner(it) },
                            filterSheet = filterSheet,
                        )
                        HomePage.SOURCES -> BrowseScreen(
                            onOpenSource = onOpenSource,
                            onOpenExtension = onOpenExtension,
                            onOpenRepos = onOpenRepos,
                            onOpenSearch = ::openSearch,
                            onOpenModuleLibrary = onOpenModuleLibrary,
                            onOpenHikariDetails = onOpenHikariDetails,
                            onOpenSoraDetails = onOpenSoraDetails,
                            embedded = true,
                        )
                    }
                }
            }
        }
    }
}

/** «Главная | Источники», the search and, when asked, «Подборка и фильтры» by it. */
@Composable
internal fun HomeTopBar(
    page: HomePage,
    onPage: (HomePage) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    /** «Фильтры → У поиска»: the number of active filters; null — no filter button. */
    filterCount: Int? = null,
    onFilters: () -> Unit = {},
) {
    PagesHeader(
        titles = HomePage.entries.map { it.title },
        selected = page.ordinal,
        onSelect = { onPage(HomePage.entries[it]) },
        modifier = modifier,
    ) {
        if (filterCount != null) {
            Box {
                GlassIconButton(Icons.Rounded.Tune, "Подборка и фильтры", onFilters, size = 40.dp, highlighted = filterCount > 0)
                if (filterCount > 0) {
                    Box(
                        Modifier.align(Alignment.TopEnd).size(16.dp).clip(CircleShape).background(Hikari.colors.accent),
                        contentAlignment = Alignment.Center,
                    ) { Text("$filterCount", style = MaterialTheme.typography.labelSmall, color = Hikari.colors.onAccent) }
                }
            }
        }
        GlassIconButton(Icons.Rounded.Search, "Поиск", onSearch, size = 40.dp)
    }
}

@Composable
fun HomeContent(
    state: HomeState,
    onOpen: (CatalogAnime) -> Unit,
    onOpenAnime: (Long) -> Unit,
    onPlay: (ContinueItem) -> Unit,
    onListing: (CatalogListing) -> Unit,
    onFilter: (CatalogFilter) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    /** «Раскладка → Главная»: the rows above the catalogue, in this order; the missing ones are hidden. */
    sections: List<HomeSection> = HomeSection.DEFAULT,
    /** «Тема и раскладка → Фильтры». */
    filters: FilterPlacement = FilterPlacement.ROW,
    filterCorner: FabCorner = FabCorner.BOTTOM_END,
    onFilterCorner: (FabCorner) -> Unit = {},
    /** The filter sheet is open; the top bar opens it too («У поиска»). */
    filterSheet: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    onChooseList: ((CatalogAnime) -> Unit)? = null,
) {
    val bottom = LocalBottomBarPadding.current
    val feed = state.feed
    var showFilters by filterSheet
    // «Плавающая»: the round button shows while the row with «Фильтры» is out of sight (or hidden altogether).
    val rowInSight by remember(sections) {
        derivedStateOf { HomeSection.LISTING in sections && gridState.layoutInfo.visibleItemsInfo.any { it.key == "listing" } }
    }

    // Infinite scroll: the next page is requested when the end of the grid comes close.
    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 9
        }
    }
    LaunchedEffect(nearEnd, feed.items.size, feed.loading) {
        if (nearEnd && feed.items.isNotEmpty() && !feed.loading) onLoadMore()
    }

    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        columns = posterCells(108),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = gridEdge(), end = gridEdge(), top = 8.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(gridGapX()),
        verticalArrangement = Arrangement.spacedBy(gridGapY()),
    ) {
        // The rows above the catalogue in the order the user put them; a hidden one is left out.
        for (section in sections) {
            when (section) {
                HomeSection.CONTINUE -> if (state.continueItems.isNotEmpty()) {
                    fullWidth("continue") {
                        Column {
                            SectionHeader("Продолжить просмотр", startPadding = 0.dp)
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = gridEdge()),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.bleed(gridEdge()),
                            ) {
                                items(state.continueItems, key = { it.ownerId }) { item ->
                                    ContinueCard(
                                        title = item.title,
                                        subtitle = continueSubtitle(item),
                                        cover = item.cover,
                                        sourceId = item.sourceId,
                                        progress = item.progress,
                                        onClick = { onPlay(item) },
                                        onLongClick = { onOpenAnime(item.ownerId) },
                                    )
                                }
                            }
                        }
                    }
                }
                HomeSection.LISTING -> fullWidth("listing") {
                    ListingBar(
                        filter = state.filter,
                        lists = state.lists,
                        onListing = onListing,
                        showFilters = filters != FilterPlacement.TOP,
                        onOpenFilters = { showFilters = true },
                        onReset = { onFilter(state.filter.withoutSheetFilters()) },
                    )
                }
            }
        }

        when {
            feed.items.isEmpty() && feed.error != null -> fullWidth("error") {
                EmptyState(
                    icon = Icons.Rounded.CloudOff,
                    title = "Не удалось загрузить каталог",
                    message = "${feed.error}\n\nКаталог загружается с ${state.mirror}. Если сайт недоступен, выберите другое зеркало в настройках.",
                    actionLabel = "Повторить",
                    onAction = onRetry,
                    secondaryLabel = "Другое",
                    onSecondary = onOpenSettings,
                )
            }
            feed.items.isEmpty() && feed.loading -> items(12, key = { "placeholder$it" }) { PosterPlaceholder() }
            feed.items.isEmpty() -> fullWidth("empty") {
                EmptyState(
                    icon = Icons.Rounded.SearchOff,
                    title = "Ничего не нашлось",
                    message = "Под выбранные фильтры не подходит ни одно аниме.",
                    actionLabel = if (state.filter.activeCount > 0) "Сбросить фильтры" else null,
                    onAction = { onFilter(state.filter.withoutSheetFilters()) },
                )
            }
            else -> {
                items(feed.items, key = { it.id }) { item ->
                    PosterCard(
                        title = item.title,
                        cover = item.poster ?: item.posterLarge,
                        sourceId = Shikimori.SOURCE_ID,
                        onClick = { onOpen(item) },
                        onLongClick = onChooseList?.let { choose -> { choose(item) } },
                        score = state.scores[item.id]?.let(::formatScore) ?: item.scoreText,
                        subtitle = feedSubtitle(item, state.filter.listing),
                        inLibrary = item.url in state.favoriteUrls,
                    )
                }
                if (feed.loading) {
                    fullWidth("loadingMore") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = Hikari.colors.accent)
                        }
                    }
                } else if (feed.error != null) {
                    fullWidth("loadMoreError") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "Не удалось загрузить следующую страницу",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onRetry) { Text("Повторить", color = Hikari.colors.accent) }
                        }
                    }
                }
            }
        }
    }

    if (filters == FilterPlacement.FLOATING) {
        FloatingFilterButton(
            visible = !rowInSight && feed.error == null,
            count = state.filter.activeCount,
            corner = filterCorner,
            bottom = bottom + 8.dp,
            onCorner = onFilterCorner,
            onClick = { showFilters = true },
        )
    }
    }

    if (showFilters) {
        CatalogFilterSheet(
            adult = state.adult,
            lists = state.lists,
            filter = state.filter,
            onApply = {
                onFilter(it)
                showFilters = false
            },
            onDismiss = { showFilters = false },
        )
    }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

/** The line under a poster: episodes for ongoings, otherwise the kind and the year. */
internal fun feedSubtitle(item: CatalogAnime, listing: CatalogListing): String? = when (listing) {
    CatalogListing.ONGOING -> item.episodesText ?: item.kindAndYear
    CatalogListing.ANNOUNCED -> item.season?.let(::seasonTitle)?.let { s -> listOfNotNull(item.kindTitle, s).joinToString(" · ") }
        ?: item.kindAndYear
    else -> item.kindAndYear
}

internal fun continueSubtitle(item: ContinueItem): String = if (item.isNext) {
    "Далее: ${item.episodeTitle}"
} else {
    listOfNotNull(item.episodeTitle, remainingText(item.positionMs, item.durationMs)).joinToString(" · ")
}

/** "TV-сериал · Экшен, Драма · без Этти · Осень 2026 · ★ 7+ · по рейтингу MAL". */
internal fun filterSummary(filter: CatalogFilter, lists: List<app.hikari.data.db.CategoryEntity> = emptyList()): String? {
    fun names(values: Collection<String>, options: List<FilterOption>) =
        options.filter { it.value in values }.joinToString(", ") { it.title }
    fun shortList(list: List<String>) = if (list.size > 3) "${list.take(3).joinToString(", ")} +${list.size - 3}" else list.joinToString(", ")
    val parts = buildList {
        if (filter.statuses.isNotEmpty()) add(names(filter.statuses, CatalogOptions.STATUSES))
        if (filter.standaloneMovie) add(STANDALONE_MOVIE)
        filter.allKinds.takeIf { it.isNotEmpty() && !filter.standaloneMovie }?.let { kinds ->
            add(shortList((CatalogOptions.KINDS + CatalogOptions.TV_LENGTHS).filter { it.value in kinds }.map { o ->
                if (o in CatalogOptions.TV_LENGTHS) "TV: ${o.title.lowercase()}" else o.title
            }))
        }
        filter.demographic?.let { CatalogGenres.title(it) }?.let(::add)
        if (filter.genres.isNotEmpty()) add(shortList(filter.genres.mapNotNull(CatalogGenres::title).sorted()))
        if (filter.excludedGenres.isNotEmpty()) add("без " + shortList(filter.excludedGenres.mapNotNull(CatalogGenres::title).sorted()))
        filter.seasonValue()?.let { add(seasonTitle(it)) }
        filter.minScore?.let { add("★ $it+") }
        rangeText(filter.durationFrom, filter.durationTo, "мин")?.let { add("серия $it") }
        rangeText(filter.episodesFrom, filter.episodesTo, "эп.")?.let(::add)
        if (filter.ratings.isNotEmpty()) add(names(filter.ratings, CatalogOptions.RATINGS))
        if (filter.origins.isNotEmpty()) add(shortList(CatalogOptions.ORIGINS.filter { it.value in filter.origins }.map { it.title }))
        filter.studio?.let { add(it.name) }
        if (filter.hasLibrary) {
            val titles = libraryOptions(lists).toMap()
            filter.libraryIn.mapNotNull { titles[it] }.takeIf { it.isNotEmpty() }?.let { add(shortList(it)) }
            filter.libraryOut.mapNotNull { titles[it] }.takeIf { it.isNotEmpty() }?.let { add("кроме " + shortList(it)) }
        }
        if (filter.order != CatalogOrder.DEFAULT) add(filter.order.summary)
    }
    return parts.filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { null }
}

/** «10–30 мин», «от 12 эп.», «до 24 мин»; null for an open range. */
internal fun rangeText(from: Int?, to: Int?, unit: String): String? = when {
    from != null && to != null -> if (from == to) "$from $unit" else "$from–$to $unit"
    from != null -> "от $from $unit"
    to != null -> "до $to $unit"
    else -> null
}

/**
 * «Подборка и фильтры» in one button: the chosen listing and the number of filters on it; the sheet holds the
 * listing, the sorting and every filter. Under it, what is filtered and «Сбросить».
 */
@Composable
private fun ListingBar(
    filter: CatalogFilter,
    lists: List<app.hikari.data.db.CategoryEntity>,
    onListing: (CatalogListing) -> Unit,
    showFilters: Boolean,
    onOpenFilters: () -> Unit,
    onReset: () -> Unit,
) {
    Column(Modifier.padding(top = 4.dp)) {
        if (showFilters) {
            val count = filter.activeCount
            Pill(
                text = filter.listing.title + if (count > 0) " · фильтров: $count" else " · фильтры и сортировка",
                selected = count > 0,
                onClick = onOpenFilters,
                icon = Icons.Rounded.Tune,
            )
        } else {
            // «У поиска»: the button is at the top; here only which listing it is.
            Text(filter.listing.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        }
        val summary = filterSummary(filter, lists)
        if (summary != null) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onReset) { Text("Сбросить", color = Hikari.colors.accent) }
            }
        } else {
            Spacer(Modifier.height(2.dp))
        }
    }
}
