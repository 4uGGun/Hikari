package app.hikari.ui.search

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.Shikimori
import app.hikari.container
import app.hikari.data.safeTitle
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.ErrorState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PosterCard
import app.hikari.ui.components.PosterPlaceholder
import app.hikari.ui.components.SegmentedTabs
import app.hikari.ui.components.Tag
import app.hikari.ui.favorites.rememberCatalogListPicker
import app.hikari.ui.launchCatching
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.util.languageName
import app.hikari.util.languageLabel
import app.hikari.util.plural
import eu.kanade.tachiyomi.animesource.model.SAnime
import app.hikari.ui.theme.gridEdge
import app.hikari.ui.theme.gridGapX
import app.hikari.ui.theme.gridGapY
import app.hikari.ui.theme.posterCells
import app.hikari.ui.theme.shelfWidth

@Composable
fun SearchScreen(
    initialQuery: String?,
    onOpenAnime: (Long) -> Unit,
    onOpenSource: (Long, String) -> Unit,
    onOpenSources: () -> Unit,
    forceSources: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val vm: SearchViewModel = viewModel { SearchViewModel(context.container, initialQuery, forceSources) }
    SearchScreen(vm, autoFocusEmpty = initialQuery.isNullOrBlank(), onOpenAnime, onOpenSource, onOpenSources, onBack)
}

/** The search with a view model owned by the caller (the home screen keeps one for its search button). */
@Composable
fun SearchScreen(
    vm: SearchViewModel,
    autoFocusEmpty: Boolean,
    onOpenAnime: (Long) -> Unit,
    onOpenSource: (Long, String) -> Unit,
    onOpenSources: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val titles by vm.titles.collectAsStateWithLifecycle()
    val settings by vm.history.collectAsStateWithLifecycle()
    val shikimoriUser by context.container.shikimoriAccount.user.collectAsStateWithLifecycle()
    val chooseList = rememberCatalogListPicker(context.container.library, context.container.listSync, shikimoriUser != null)
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    SearchContent(
        state = state,
        titles = titles,
        grouped = settings.searchGrouped,
        history = settings.searchHistory,
        onQueryChange = vm::setQuery,
        onSearch = { vm.search(it) },
        onClearHistory = vm::clearHistory,
        onToggleOnlyResults = vm::toggleOnlyWithResults,
        onGroupedChange = vm::setGrouped,
        onOpen = { sourceId, anime -> scope.launchCatching(snackbar) { onOpenAnime(vm.open(sourceId, anime)) } },
        onOpenSource = onOpenSource,
        onOpenSources = onOpenSources,
        autoFocus = autoFocusEmpty && state.submitted == null,
        onModeChange = vm::setInSources,
        onOpenCatalog = { item -> scope.launchCatching(snackbar) { onOpenAnime(vm.openCatalog(item)) } },
        onChooseCatalogList = chooseList,
        onLoadMoreCatalog = vm::loadMoreCatalog,
        onRetryCatalog = vm::retryCatalog,
        onBack = onBack,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchContent(
    state: SearchState,
    history: List<String>,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onClearHistory: () -> Unit,
    onToggleOnlyResults: () -> Unit,
    onOpen: (Long, SAnime) -> Unit,
    onOpenSource: (Long, String) -> Unit,
    onOpenSources: () -> Unit,
    autoFocus: Boolean = false,
    titles: List<TitleResult> = emptyList(),
    grouped: Boolean = false,
    onGroupedChange: (Boolean) -> Unit = {},
    onModeChange: (Boolean) -> Unit = {},
    onOpenCatalog: (CatalogAnime) -> Unit = {},
    onChooseCatalogList: ((CatalogAnime) -> Unit)? = null,
    onLoadMoreCatalog: () -> Unit = {},
    onRetryCatalog: () -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    val bottom = LocalBottomBarPadding.current
    val focus = LocalFocusManager.current
    var picker by remember { mutableStateOf<TitleResult?>(null) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().padding(start = if (onBack != null) 12.dp else 16.dp, end = 16.dp, top = 12.dp)) {
            // The field is the header: «Поиск» opens from the search button, the title would only repeat it.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onBack, size = 42.dp)
                    Spacer(Modifier.width(10.dp))
                }
                SearchField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    onSearch = {
                        focus.clearFocus()
                        onSearch(state.query)
                    },
                    placeholder = if (state.inSources) "Название в источниках…" else "Название аниме…",
                    autoFocus = autoFocus,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            SegmentedTabs(
                titles = listOf("Каталог", "В источниках"),
                selected = if (state.inSources) 1 else 0,
                onSelect = { onModeChange(it == 1) },
            )
        }
        if (state.submitted == null) {
            Column(Modifier.padding(16.dp)) {
                if (history.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Недавние запросы", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = onClearHistory) { Text("Очистить") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        history.forEach { q ->
                            Pill(q, selected = false, icon = Icons.Rounded.History, onClick = {
                                onQueryChange(q)
                                onSearch(q)
                            })
                        }
                    }
                }
                if (state.inSources) {
                    EmptyState(
                        icon = Icons.Rounded.TravelExplore,
                        title = "Поиск в источниках",
                        message = "Ищите сразу во всех источниках выбранных языков. Одинаковые тайтлы из разных источников собираются в одну карточку.",
                    )
                } else {
                    EmptyState(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "Поиск аниме",
                        message = "Ищите по каталогу Shikimori. На странице тайтла Hikari сам найдёт серии в ваших источниках.",
                    )
                }
            }
            return@Column
        }
        if (!state.inSources) {
            CatalogResults(
                state = state,
                bottom = bottom,
                onOpen = onOpenCatalog,
                onChooseList = onChooseCatalogList,
                onLoadMore = onLoadMoreCatalog,
                onRetry = onRetryCatalog,
                onSearchSources = { onModeChange(true) },
            )
            return@Column
        }
        if (state.sourcesQuery != state.submitted) {
            PlaceholderGrid(bottom)
            return@Column
        }
        if (!state.hasSources) {
            EmptyState(
                icon = Icons.Rounded.Extension,
                title = "Нет источников",
                message = "Установите расширение или добавьте модуль в разделе «Источники», чтобы искать аниме. Если источники уже есть — проверьте выбранные языки.",
                actionLabel = "Открыть «Источники»",
                onAction = onOpenSources,
            )
            return@Column
        }
        val (done, total) = state.progress
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill("Вместе", selected = grouped, onClick = { onGroupedChange(true) }, icon = Icons.Rounded.GridView)
            Pill("По источникам", selected = !grouped, onClick = { onGroupedChange(false) }, icon = Icons.AutoMirrored.Rounded.ViewList)
            if (!grouped) {
                Pill("Только с результатами", selected = state.onlyWithResults, onClick = onToggleOnlyResults, icon = Icons.Rounded.FilterList)
            }
        }
        Text(
            statusLine(state, titles, grouped),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
        )
        if (done < total) {
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else done.toFloat() / total },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(3.dp).clip(CircleShape),
                color = Hikari.colors.accent,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                drawStopIndicator = {},
            )
        }
        Crossfade(grouped, label = "searchMode") { together ->
            if (together) {
                GroupedResults(
                    state = state,
                    titles = titles,
                    bottom = bottom,
                    onOpen = { t ->
                        if (t.hits.size == 1) onOpen(t.hits[0].sourceId, t.hits[0].anime) else picker = t
                    },
                    onShowSources = { onGroupedChange(false) },
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(top = 8.dp, bottom = bottom),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(state.visibleResults, key = { it.sourceId }) { result ->
                        SourceResultRow(
                            result,
                            onOpen = { onOpen(result.sourceId, it) },
                            onMore = { onOpenSource(result.sourceId, state.submitted) },
                        )
                    }
                }
            }
        }
    }
    picker?.let { t ->
        SourcePickerSheet(
            title = t,
            onPick = { hit ->
                picker = null
                onOpen(hit.sourceId, hit.anime)
            },
            onDismiss = { picker = null },
        )
    }
}

@Composable
private fun PlaceholderGrid(bottom: androidx.compose.ui.unit.Dp) {
    LazyVerticalGrid(
        columns = posterCells(108),
        contentPadding = PaddingValues(start = gridEdge(), end = gridEdge(), top = 14.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(gridGapX()),
        verticalArrangement = Arrangement.spacedBy(gridGapY()),
        userScrollEnabled = false,
        modifier = Modifier.fillMaxSize(),
    ) {
        items(9) { PosterPlaceholder() }
    }
}

/** Shikimori results: tap opens the anime page, where the episodes are found in the sources. */
@Composable
private fun CatalogResults(
    state: SearchState,
    bottom: androidx.compose.ui.unit.Dp,
    onOpen: (CatalogAnime) -> Unit,
    onChooseList: ((CatalogAnime) -> Unit)?,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSearchSources: () -> Unit,
) {
    val cs = state.catalog
    when {
        cs.items.isEmpty() && cs.error != null -> {
            ErrorState(cs.error, onRetry, secondaryLabel = "Искать в источниках", onSecondary = onSearchSources)
            return
        }
        cs.items.isEmpty() && (cs.loading || cs.query != state.submitted) -> {
            PlaceholderGrid(bottom)
            return
        }
        cs.items.isEmpty() -> {
            EmptyState(
                icon = Icons.Rounded.SearchOff,
                title = "Ничего не найдено",
                message = "В каталоге нет такого названия. Попробуйте другое написание или поищите прямо в источниках.",
                actionLabel = "Искать в источниках",
                onAction = onSearchSources,
            )
            return
        }
    }
    val gridState = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 9
        }
    }
    LaunchedEffect(nearEnd, cs.items.size, cs.loading) {
        if (nearEnd && !cs.loading) onLoadMore()
    }
    LazyVerticalGrid(
        columns = posterCells(108),
        state = gridState,
        contentPadding = PaddingValues(start = gridEdge(), end = gridEdge(), top = 14.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(gridGapX()),
        verticalArrangement = Arrangement.spacedBy(gridGapY()),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(cs.items, key = { it.id }) { item ->
            PosterCard(
                title = item.title,
                cover = item.poster ?: item.posterLarge,
                sourceId = Shikimori.SOURCE_ID,
                onClick = { onOpen(item) },
                onLongClick = onChooseList?.let { choose -> { choose(item) } },
                score = item.scoreText,
                subtitle = item.kindAndYear,
                inLibrary = item.url in state.favoriteUrls,
            )
        }
        if (cs.loading) {
            item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = Hikari.colors.accent)
                }
            }
        } else if (cs.error != null) {
            item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text("Не удалось загрузить ещё · Повторить", color = Hikari.colors.accent)
                }
            }
        } else {
            item(key = "sources", span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = onSearchSources, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Нет нужного? Искать «${cs.query}» в источниках",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun statusLine(state: SearchState, titles: List<TitleResult>, grouped: Boolean): String {
    val (done, total) = state.progress
    val sources = plural(total, "источник", "источника", "источников")
    val ofSources = plural(total, "источника", "источников", "источников")
    return when {
        done < total -> "Ответили $done из $ofSources"
        grouped -> {
            val found = titles.size
            val failed = state.failed.size
            buildString {
                append(if (found == 0) "Ничего не найдено" else "Найдено: " + plural(found, "тайтл", "тайтла", "тайтлов"))
                append(" · ").append(sources)
                if (failed > 0) append(" · без ответа: ").append(failed)
            }
        }
        else -> {
            val withResults = state.results.count { (it.state as? ResultState.Success)?.items?.isNotEmpty() == true }
            "Нашли в $withResults из $ofSources"
        }
    }
}

@Composable
private fun GroupedResults(
    state: SearchState,
    titles: List<TitleResult>,
    bottom: androidx.compose.ui.unit.Dp,
    onOpen: (TitleResult) -> Unit,
    onShowSources: () -> Unit,
) {
    val loading = state.loading
    if (!loading && titles.isEmpty()) {
        val failed = state.failed
        EmptyState(
            icon = Icons.Rounded.SearchOff,
            title = "Ничего не найдено",
            message = if (failed.isEmpty()) {
                "Попробуйте другое написание — например, название на английском или ромадзи."
            } else {
                "Часть источников не ответила (${failed.size}). Попробуйте позже или другое написание названия."
            },
            actionLabel = if (failed.isEmpty()) null else "Подробнее по источникам",
            onAction = if (failed.isEmpty()) null else onShowSources,
        )
        return
    }
    LazyVerticalGrid(
        columns = posterCells(112),
        contentPadding = PaddingValues(start = gridEdge(), end = gridEdge(), top = 10.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(gridGapX()),
        verticalArrangement = Arrangement.spacedBy(gridGapY()),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(titles, key = { it.id }) { t ->
            val sources = t.hits.map { it.source.name }.distinct()
            PosterCard(
                title = t.title,
                cover = t.cover,
                sourceId = t.coverSourceId,
                onClick = { onOpen(t) },
                badge = if (t.sourceCount > 1) plural(t.sourceCount, "источник", "источника", "источников") else null,
                subtitle = sources.joinToString(", "),
                modifier = Modifier.animateItem(),
            )
        }
        if (loading) {
            items(if (titles.isEmpty()) 6 else 3, key = { "placeholder_$it" }) { PosterPlaceholder() }
        }
        val failed = state.failed
        if (!loading && failed.isNotEmpty()) {
            item(key = "failed", span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = onShowSources, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Не ответили: " + failed.joinToString(", ") { it.name },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcePickerSheet(title: TitleResult, onPick: (TitleHit) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text("Выберите источник", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                title.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 8.dp),
            )
            LazyColumn {
                items(title.hits) { hit ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(hit) }.padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverImage(
                            hit.anime.thumbnail_url,
                            hit.sourceId,
                            Modifier.width(46.dp).height(66.dp).clip(RoundedCornerShape(corner(10))).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(hit.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                DrawableIcon(hit.source.icon, size = 18.dp, fallbackUrl = hit.source.iconUrl)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    hit.source.name + " · " + languageLabel(hit.source.lang),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (hit.source.isSora) {
                                    Spacer(Modifier.width(6.dp))
                                    Tag("Sora")
                                }
                            }
                        }
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceResultRow(result: SourceResult, onOpen: (SAnime) -> Unit, onMore: () -> Unit) {
    Column(Modifier.animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onMore).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DrawableIcon(result.icon, size = 30.dp, fallbackUrl = result.iconUrl)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(result.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (result.isSora) {
                        Spacer(Modifier.width(6.dp))
                        Tag("Sora")
                    }
                }
                val sub = when (val s = result.state) {
                    ResultState.Loading -> "Ищем…"
                    is ResultState.Success -> if (s.items.isEmpty()) "Ничего не найдено" else "Найдено: ${s.items.size}"
                    is ResultState.Error -> s.message
                }
                Text(
                    "${languageLabel(result.lang)} · $sub",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result.state is ResultState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        when (val s = result.state) {
            ResultState.Loading -> LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                userScrollEnabled = false,
            ) {
                items(4) { PosterPlaceholder(Modifier.width(shelfWidth(118))) }
            }
            is ResultState.Success -> if (s.items.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(s.items) { anime ->
                        PosterCard(
                            title = anime.safeTitle().orEmpty(),
                            cover = anime.thumbnail_url,
                            sourceId = result.sourceId,
                            onClick = { onOpen(anime) },
                            modifier = Modifier.width(shelfWidth(118)),
                        )
                    }
                }
            }
            is ResultState.Error -> Unit
        }
    }
}

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
) {
    val colors = Hikari.colors
    val focusRequester = remember { FocusRequester() }
    if (autoFocus) {
        LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(corner(18)))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, colors.glassBorder, RoundedCornerShape(corner(18)))
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onValueChange("") }) {
                Icon(Icons.Rounded.Close, "Очистить", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
