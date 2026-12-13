package app.hikari.ui.source

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.hikari.container
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.ErrorState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.Pill
import app.hikari.ui.components.PosterCard
import app.hikari.ui.components.PosterPlaceholder
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.launchCatching
import app.hikari.ui.search.SearchField
import app.hikari.ui.webview.WebViewActivity
import app.hikari.util.languageLabel
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import eu.kanade.tachiyomi.animesource.model.SAnime
import app.hikari.ui.theme.gridEdge
import app.hikari.ui.theme.gridGapX
import app.hikari.ui.theme.gridGapY
import app.hikari.ui.theme.posterCells

@Composable
fun SourceScreen(
    sourceId: Long,
    startLatest: Boolean,
    initialQuery: String?,
    onBack: () -> Unit,
    onOpenAnime: (Long) -> Unit,
    onOpenPrefs: () -> Unit,
) {
    val context = LocalContext.current
    val vm: SourceViewModel = viewModel { SourceViewModel(context.container, sourceId, startLatest, initialQuery) }
    val state by vm.state.collectAsStateWithLifecycle()
    val inLibrary by vm.inLibrary.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var showFilters by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    SourceContent(
        state = state,
        inLibrary = inLibrary,
        onBack = onBack,
        onQuery = vm::setQuery,
        onSearch = {
            focus.clearFocus()
            vm.search()
        },
        onListing = vm::setListing,
        onFilters = { showFilters = true },
        onLoadMore = vm::loadNext,
        onRetry = vm::retry,
        onOpen = { anime -> scope.launchCatching(snackbar) { onOpenAnime(vm.open(anime)) } },
        onWebView = { state.baseUrl?.let { context.startActivity(WebViewActivity.intent(context, it, sourceId, state.name)) } },
        onPrefs = onOpenPrefs,
    )

    if (showFilters) {
        FilterSheet(
            filters = vm.filters,
            version = vm.filterVersion,
            onChanged = vm::onFilterChanged,
            onReset = vm::resetFilters,
            onApply = {
                showFilters = false
                vm.applyFilters()
            },
            onDismiss = { showFilters = false },
        )
    }
}

@Composable
fun SourceContent(
    state: SourceState,
    inLibrary: Set<String>,
    onBack: () -> Unit,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onListing: (Listing) -> Unit,
    onFilters: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (SAnime) -> Unit,
    onWebView: () -> Unit,
    onPrefs: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    val shouldLoad by remember {
        derivedStateOf {
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= gridState.layoutInfo.totalItemsCount - 8
        }
    }
    // Also after each load: a short page that fits on the screen asks for the next one.
    LaunchedEffect(gridState, state.listing, state.items.size, state.loading) {
        snapshotFlow { shouldLoad }.collect { if (it) onLoadMore() }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            state.name,
            subtitle = if (state.lang.isNotBlank()) languageLabel(state.lang) else null,
            onBack = onBack,
        ) {
            if (state.baseUrl != null) GlassIconButton(Icons.Rounded.Language, "Открыть в WebView", onWebView, size = 42.dp)
            if (state.configurable) GlassIconButton(Icons.Rounded.Settings, "Настройки источника", onPrefs, size = 42.dp)
        }
        if (state.missing) {
            EmptyState(Icons.Rounded.Extension, "Источник не установлен", "Установите расширение этого источника в разделе «Другое» → «Источники».")
            return@Column
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            SearchField(state.query, onQuery, onSearch = onSearch, placeholder = "Поиск в ${state.name}")
            Spacer(Modifier.height(10.dp))
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.supportsPopular) {
                item { Pill(Listing.POPULAR.title, state.listing == Listing.POPULAR, { onListing(Listing.POPULAR) }) }
            }
            if (state.supportsLatest) {
                item { Pill(Listing.LATEST.title, state.listing == Listing.LATEST, { onListing(Listing.LATEST) }) }
            }
            if (state.hasFilters) {
                item { Pill("Фильтры", false, onFilters, icon = Icons.Rounded.FilterList) }
            }
        }
        if (state.fromCatalog && state.listing != Listing.SEARCH) {
            val checking = state.checking
            Text(
                if (checking != null && checking.second > 0) {
                    "Ищем подборку Shikimori в «${state.name}»: ${checking.first} из ${checking.second}"
                } else {
                    "Подборка Shikimori — только то, что есть в «${state.name}»"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        LazyVerticalGrid(
            columns = posterCells(112),
            state = gridState,
            contentPadding = PaddingValues(start = gridEdge(), end = gridEdge(), top = 4.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(gridGapX()),
            verticalArrangement = Arrangement.spacedBy(gridGapY()),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            items(state.items, key = { it.safeUrl() ?: it.hashCode().toString() }) { anime ->
                PosterCard(
                    title = anime.safeTitle().orEmpty(),
                    cover = anime.thumbnail_url,
                    sourceId = state.sourceId,
                    onClick = { onOpen(anime) },
                    inLibrary = anime.safeUrl() in inLibrary,
                )
            }
            if (state.loading) {
                items(if (state.items.isEmpty()) 12 else 3) { PosterPlaceholder() }
            }
            val error = state.error
            if (error != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    ErrorState(
                        error,
                        onRetry = onRetry,
                        secondaryLabel = if (state.baseUrl != null) "Открыть в WebView" else null,
                        onSecondary = onWebView,
                    )
                }
            } else if (state.fromCatalog && state.listing == Listing.SEARCH && state.query.isBlank() && state.items.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(
                        Icons.Rounded.Search,
                        "Введите название",
                        "Или откройте «${Listing.POPULAR.title}» и «${Listing.LATEST.title}» — подборки Shikimori, найденные в этом модуле.",
                    )
                }
            } else if (state.searchRequiresQuery && state.listing == Listing.SEARCH && state.query.isBlank() && state.items.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(Icons.Rounded.Search, "Введите название", "Поиск покажет тайтлы из этого источника.")
                }
            } else if (!state.loading && state.items.isEmpty() && !state.hasNext) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    if (state.fromCatalog && state.listing != Listing.SEARCH) {
                        EmptyState(Icons.Rounded.SearchOff, "Из подборки ничего не нашлось", "В этом модуле нет тайтлов из подборки Shikimori. Найдите нужный через поиск.")
                    } else {
                        EmptyState(Icons.Rounded.SearchOff, "Ничего не найдено", "Попробуйте другой запрос или фильтры.")
                    }
                }
            } else if (!state.loading && state.fromCatalog && state.listing != Listing.SEARCH && !state.hasNext) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Дальше в подборке тайтлов этого модуля не нашлось — остальное ищите через поиск",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

