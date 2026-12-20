package app.hikari.ui.search

import eu.kanade.tachiyomi.network.SourceRequestScope
import android.graphics.drawable.Drawable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.Shikimori
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.search.TitleMatcher
import app.hikari.ui.browse.languageEnabled
import app.hikari.util.Diag
import app.hikari.util.readableMessage
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

sealed interface ResultState {
    data object Loading : ResultState
    data class Success(val items: List<SAnime>) : ResultState
    data class Error(val message: String) : ResultState
}

data class SourceResult(
    val sourceId: Long,
    val name: String,
    val lang: String,
    val icon: Drawable?,
    val state: ResultState,
    val iconUrl: String? = null,
    val isSora: Boolean = false,
)

/** One title found in one or several sources. */
data class TitleResult(
    val id: String,
    val title: String,
    val cover: String?,
    val coverSourceId: Long,
    val hits: List<TitleHit>,
) {
    val sourceCount: Int get() = hits.distinctBy { it.sourceId }.size
}

data class TitleHit(val source: SourceResult, val anime: SAnime) {
    val sourceId: Long get() = source.sourceId
    val title: String get() = anime.safeTitle().orEmpty()
}

/** Results of the Shikimori catalogue for [query]. */
data class CatalogSearch(
    val query: String? = null,
    val items: List<CatalogAnime> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val page: Int = 0,
    val hasNext: Boolean = false,
)

data class SearchState(
    val query: String = "",
    val submitted: String? = null,
    val results: List<SourceResult> = emptyList(),
    val hasSources: Boolean = true,
    val onlyWithResults: Boolean = false,
    /** false — the Shikimori catalogue, true — the user's sources. */
    val inSources: Boolean = false,
    /** The query [results] belong to. */
    val sourcesQuery: String? = null,
    val catalog: CatalogSearch = CatalogSearch(),
    /** Urls of Shikimori titles in «Избранное». */
    val favoriteUrls: Set<String> = emptySet(),
) {
    val visibleResults: List<SourceResult>
        get() = results
            .filter { !onlyWithResults || (it.state is ResultState.Success && it.state.items.isNotEmpty()) }
            .sortedBy {
                when (val s = it.state) {
                    is ResultState.Success -> if (s.items.isNotEmpty()) 0 else 2
                    ResultState.Loading -> 1
                    is ResultState.Error -> 3
                }
            }
    val progress: Pair<Int, Int> get() = results.count { it.state !is ResultState.Loading } to results.size
    val loading: Boolean get() = results.any { it.state is ResultState.Loading }
    val failed: List<SourceResult> get() = results.filter { it.state is ResultState.Error }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(
    private val c: AppContainer,
    initialQuery: String?,
    /** Opened from an anime page to pick a source by hand: search the sources, keep the saved mode. */
    forceSources: Boolean = false,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchState(inSources = forceSources || c.settings.current.searchInSources))
    val state: StateFlow<SearchState> = _state.asStateFlow()
    val history = c.settings.state
    private var job: Job? = null
    private var catalogJob: Job? = null
    private val keyCache = ConcurrentHashMap<String, Set<String>>()

    /** Results of all sources merged by title, best matches first. Recomputed as sources answer. */
    val titles: StateFlow<List<TitleResult>> = _state
        .map { it.sourcesQuery to it.results }
        .distinctUntilChanged()
        .mapLatest { (query, results) ->
            if (query == null) {
                emptyList()
            } else {
                // A broken title (or matcher bug) must never take the whole screen down.
                try {
                    merge(query, results)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Diag.e(TAG, "Не удалось сгруппировать результаты", e)
                    emptyList()
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch {
            c.library.animeDao.observeFavoriteUrls(Shikimori.SOURCE_ID).collect { urls ->
                _state.update { it.copy(favoriteUrls = urls.toSet()) }
            }
        }
        if (!initialQuery.isNullOrBlank()) {
            _state.update { it.copy(query = initialQuery) }
            search()
        }
    }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    /** Switches between the catalogue and the sources; the current query is searched in the new place. */
    fun setInSources(inSources: Boolean) {
        if (_state.value.inSources == inSources) return
        c.settings.setSearchInSources(inSources)
        _state.update { it.copy(inSources = inSources) }
        val q = _state.value.submitted ?: return
        if (inSources && _state.value.sourcesQuery != q) searchSources(q)
        if (!inSources && _state.value.catalog.query != q) searchCatalog(q)
    }

    /**
     * Opens the search of the home screen afresh: an empty query in the catalogue, or in the
     * sources when [inSources] (opened from «Источники»; the saved mode is kept).
     */
    fun reset(inSources: Boolean? = null) {
        job?.cancel()
        catalogJob?.cancel()
        _state.update { SearchState(inSources = inSources ?: c.settings.current.searchInSources, favoriteUrls = it.favoriteUrls) }
    }

    fun toggleOnlyWithResults() = _state.update { it.copy(onlyWithResults = !it.onlyWithResults) }

    fun setGrouped(grouped: Boolean) = c.settings.setSearchGrouped(grouped)

    fun clearHistory() = c.settings.clearSearchHistory()

    fun search(query: String = _state.value.query) {
        val q = query.trim()
        if (q.isEmpty()) return
        c.settings.addSearchQuery(q)
        _state.update { it.copy(query = q, submitted = q) }
        if (_state.value.inSources) searchSources(q) else searchCatalog(q)
    }

    private fun searchCatalog(q: String) {
        catalogJob?.cancel()
        _state.update { it.copy(catalog = CatalogSearch(query = q, loading = true)) }
        loadCatalog(q, 1)
    }

    /** Next page of the catalogue results (infinite scroll). */
    fun loadMoreCatalog() {
        val cs = _state.value.catalog
        val q = cs.query ?: return
        if (cs.loading || !cs.hasNext || cs.error != null) return
        loadCatalog(q, cs.page + 1)
    }

    fun retryCatalog() {
        val cs = _state.value.catalog
        val q = cs.query ?: _state.value.submitted ?: return
        if (cs.loading) return
        if (cs.items.isEmpty()) searchCatalog(q) else loadCatalog(q, cs.page + 1)
    }

    private fun loadCatalog(q: String, page: Int) {
        _state.update { it.copy(catalog = it.catalog.copy(loading = true, error = null)) }
        catalogJob = viewModelScope.launch {
            try {
                val result = c.shikimori.search(q, page, censored = !c.settings.current.showNsfw)
                _state.update { st ->
                    if (st.catalog.query != q) return@update st
                    val seen = st.catalog.items.mapTo(HashSet()) { it.id }
                    val items = if (page == 1) result.items.distinctBy { it.id } else st.catalog.items + result.items.filter { seen.add(it.id) }
                    st.copy(catalog = CatalogSearch(query = q, items = items, page = page, hasNext = result.hasNext))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "Shikimori: ${e.message}")
                _state.update { st ->
                    if (st.catalog.query != q) st else st.copy(catalog = st.catalog.copy(loading = false, error = e.readableMessage()))
                }
            }
        }
    }

    /** Opens the Shikimori page of a catalogue result. */
    suspend fun openCatalog(item: CatalogAnime): Long = c.library.getOrInsert(Shikimori.SOURCE_ID, item.toSAnime())

    private fun searchSources(q: String) {
        job?.cancel()
        // Until the sources are listed the screen shows placeholders (sourcesQuery != submitted).
        _state.update { it.copy(sourcesQuery = null, results = emptyList()) }
        job = viewModelScope.launch {
            c.sources.awaitReady()
            val settings = c.settings.current
            val entries = c.sources.entries.value
            val sources = c.sources.catalogueSources()
                .filter { it.id.toString() !in settings.hiddenSources }
                .filter { it.id.toString() in settings.pinnedSources || languageEnabled(it.lang, settings.languages) }
                .sortedWith(
                    compareByDescending<AnimeCatalogueSource> { it.id.toString() in settings.pinnedSources }
                        .thenBy { it.name.lowercase() },
                )
            _state.update {
                it.copy(
                    sourcesQuery = q,
                    hasSources = sources.isNotEmpty(),
                    results = sources.map { s ->
                        val entry = entries[s.id]
                        SourceResult(
                            sourceId = s.id,
                            name = s.name,
                            lang = s.lang,
                            icon = entry?.icon,
                            state = ResultState.Loading,
                            iconUrl = entry?.iconUrl,
                            isSora = entry?.isSora == true,
                        )
                    },
                )
            }
            val semaphore = Semaphore(6)
            sources.forEach { source ->
                launch(Dispatchers.IO) {
                    val result = semaphore.withPermit {
                        val started = System.currentTimeMillis()
                        try {
                            val page = withTimeout(SEARCH_TIMEOUT_MS) { SourceRequestScope.withSource(source.id) { source.getSearchAnime(1, q, source.getFilterList()) } }
                            ResultState.Success(page.animes.filter { !it.safeTitle().isNullOrBlank() })
                        } catch (e: TimeoutCancellationException) {
                            Diag.w(TAG, "${source.name}: нет ответа за ${SEARCH_TIMEOUT_MS / 1000} с")
                            ResultState.Error("Источник не ответил вовремя")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Diag.w(TAG, "${source.name}: ошибка поиска через ${System.currentTimeMillis() - started} мс", e)
                            ResultState.Error(e.readableMessage())
                        }
                    }
                    _state.update { st ->
                        st.copy(results = st.results.map { if (it.sourceId == source.id) it.copy(state = result) else it })
                    }
                }
            }
        }
    }

    private fun merge(query: String, results: List<SourceResult>): List<TitleResult> {
        val bySource = results.associateBy { it.sourceId }
        val input = results.mapNotNull { r ->
            (r.state as? ResultState.Success)?.items?.takeIf { it.isNotEmpty() }?.let { r.sourceId to it }
        }
        return TitleMatcher.group(
            input,
            query,
            title = { it.safeTitle().orEmpty() },
            id = { it.safeUrl() ?: it.safeTitle().orEmpty() },
            keyCache = keyCache,
        ).map { g ->
            val withCover = g.hits.firstOrNull { !it.item.thumbnail_url.isNullOrBlank() }
            TitleResult(
                id = g.id,
                title = g.first.title,
                cover = withCover?.item?.thumbnail_url,
                coverSourceId = withCover?.sourceId ?: g.first.sourceId,
                hits = g.hits.mapNotNull { h -> bySource[h.sourceId]?.let { TitleHit(it, h.item) } },
            )
        }
    }

    suspend fun open(sourceId: Long, anime: SAnime): Long = c.library.getOrInsert(sourceId, anime)

    private companion object {
        const val TAG = "Search"
        const val SEARCH_TIMEOUT_MS = 30_000L
    }
}
