package app.hikari.ui.source

import eu.kanade.tachiyomi.network.SourceRequestScope
import app.hikari.sora.SoraSource
import app.hikari.sources.HikariSource

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogListing
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.util.readableMessage
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Listing(val title: String) { POPULAR("Популярное"), LATEST("Новое"), SEARCH("Поиск") }

data class SourceState(
    val sourceId: Long? = null,
    val name: String = "",
    val lang: String = "",
    val missing: Boolean = false,
    val supportsLatest: Boolean = false,
    val configurable: Boolean = false,
    val baseUrl: String? = null,
    val listing: Listing = Listing.POPULAR,
    val query: String = "",
    val items: List<SAnime> = emptyList(),
    val page: Int = 0,
    val hasNext: Boolean = true,
    val loading: Boolean = false,
    val error: String? = null,
    val hasFilters: Boolean = false,
    /** «Популярное» and «Новое» of a Sora module: Shikimori's list looked up in the module. */
    val fromCatalog: Boolean = false,
    /** While looking up a catalogue page in the module: titles checked out of all. */
    val checking: Pair<Int, Int>? = null,
    val supportsPopular: Boolean = true,
    val searchRequiresQuery: Boolean = false,
)

class SourceViewModel(
    private val c: AppContainer,
    private val sourceId: Long,
    startLatest: Boolean,
    initialQuery: String?,
) : ViewModel() {
    private val _state = MutableStateFlow(SourceState())
    val state: StateFlow<SourceState> = _state.asStateFlow()
    private var source: AnimeCatalogueSource? = null
    var filters: AnimeFilterList = AnimeFilterList()
        private set
    var filterVersion by mutableIntStateOf(0)
        private set
    private var job: Job? = null

    val inLibrary: StateFlow<Set<String>> = c.library.animeDao.observeLibrary()
        .map { list -> list.filter { it.anime.source == sourceId }.map { it.anime.url }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    init {
        viewModelScope.launch {
            val s = c.sources.await(sourceId) as? AnimeCatalogueSource
            source = s
            if (s == null) {
                _state.update { it.copy(missing = true, name = "Источник не найден", hasNext = false) }
                return@launch
            }
            filters = runCatching { s.getFilterList() }.getOrDefault(AnimeFilterList())
            val sora = s is SoraSource
            val popular = (s as? HikariSource)?.supportsPopular ?: true
            val latest = s.supportsLatest || sora
            val searchRequiresQuery = sora || s is HikariSource
            c.settings.markSourceOpened(s.id)
            val listing = when {
                !initialQuery.isNullOrBlank() -> Listing.SEARCH
                startLatest && latest -> Listing.LATEST
                popular -> Listing.POPULAR
                latest -> Listing.LATEST
                else -> Listing.SEARCH
            }
            _state.update {
                it.copy(
                    sourceId = s.id,
                    name = s.name,
                    lang = s.lang,
                    supportsLatest = latest,
                    supportsPopular = popular,
                    searchRequiresQuery = searchRequiresQuery,
                    hasNext = listing != Listing.SEARCH || !searchRequiresQuery || !initialQuery.isNullOrBlank(),
                    configurable = s is ConfigurableAnimeSource ||
                        (s is HikariSource && (s.manifest.settings.isNotEmpty() || s.loginUrl != null)),
                    baseUrl = when (s) {
                        is HikariSource -> s.loginUrl
                        is AnimeHttpSource -> runCatching { s.baseUrl }.getOrNull()
                        else -> null
                    },
                    listing = listing,
                    query = initialQuery.orEmpty(),
                    hasFilters = filters.isNotEmpty(),
                    fromCatalog = sora,
                )
            }
            loadNext()
        }
    }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun setListing(listing: Listing) {
        if (listing == _state.value.listing && listing != Listing.SEARCH) return
        reset(listing)
    }

    fun search() = reset(Listing.SEARCH)

    fun applyFilters() = reset(Listing.SEARCH)

    fun resetFilters() {
        val s = source ?: return
        filters = runCatching { s.getFilterList() }.getOrDefault(AnimeFilterList())
        filterVersion++
    }

    fun onFilterChanged() {
        filterVersion++
    }

    fun retry() {
        _state.update { it.copy(error = null, hasNext = true) }
        loadNext()
    }

    private fun reset(listing: Listing) {
        job?.cancel()
        _state.update {
            val idle = listing == Listing.SEARCH && it.searchRequiresQuery && it.query.isBlank()
            it.copy(listing = listing, items = emptyList(), page = 0, hasNext = !idle, error = null, loading = false, checking = null)
        }
        loadNext()
    }

    fun loadNext() {
        val s = source ?: return
        val st = _state.value
        if (st.loading || !st.hasNext || st.error != null) return
        if (st.searchRequiresQuery && st.listing == Listing.SEARCH && st.query.isBlank()) return
        _state.update { it.copy(loading = true) }
        if (st.fromCatalog && st.listing != Listing.SEARCH) {
            job = viewModelScope.launch(Dispatchers.IO) { discover(s, st.listing, st.page + 1) }
            return
        }
        job = viewModelScope.launch(Dispatchers.IO) {
            val page = st.page + 1
            try {
                val result = when (st.listing) {
                    Listing.POPULAR -> SourceRequestScope.withSource(s.id) { s.getPopularAnime(page) }
                    Listing.LATEST -> SourceRequestScope.withSource(s.id) { s.getLatestUpdates(page) }
                    Listing.SEARCH -> SourceRequestScope.withSource(s.id) { s.getSearchAnime(page, st.query.trim(), filters) }
                }
                _state.update { cur ->
                    val known = cur.items.mapNotNull { it.safeUrl() }.toHashSet()
                    val fresh = result.animes.filter { a -> a.safeUrl()?.let { known.add(it) } == true && !a.safeTitle().isNullOrBlank() }
                    cur.copy(
                        items = cur.items + fresh,
                        page = page,
                        hasNext = result.hasNextPage && fresh.isNotEmpty(),
                        loading = false,
                    )
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(loading = false) }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = e.readableMessage()) }
            }
        }
    }

    private val discovery = SoraDiscovery({ listing, page ->
        c.shikimori.list(CatalogFilter(listing = listing), page, limit = SoraDiscovery.PAGE_SIZE)
    })

    /**
     * Loads catalogue pages from [first] until enough titles of the module were found (a module rarely has
     * every popular title), at most a few pages per call.
     */
    private suspend fun discover(s: AnimeCatalogueSource, listing: Listing, first: Int) {
        val catalogListing = if (listing == Listing.LATEST) CatalogListing.ONGOING else CatalogListing.POPULAR
        var page = first
        var found = 0
        try {
            while (true) {
                val result = discovery.page(
                    s, catalogListing, page,
                    onFound = { anime ->
                        _state.update { cur ->
                            val url = anime.safeUrl()
                            if (url == null || cur.items.any { it.safeUrl() == url }) cur else cur.copy(items = cur.items + anime)
                        }
                    },
                    onProgress = { done, total -> _state.update { it.copy(checking = done to total) } },
                )
                found += result.found
                if (result.error != null) throw result.error
                _state.update { it.copy(page = page, hasNext = result.hasNext) }
                if (!result.hasNext || found >= MIN_FOUND || page - first + 1 >= MAX_PAGES_PER_LOAD) break
                page++
            }
            // Several pages without a single title: the module has little of this list, stop here.
            _state.update { it.copy(loading = false, checking = null, hasNext = it.hasNext && found > 0) }
        } catch (e: CancellationException) {
            _state.update { it.copy(loading = false, checking = null) }
            throw e
        } catch (e: Throwable) {
            _state.update { it.copy(loading = false, checking = null, error = e.readableMessage()) }
        }
    }

    suspend fun open(anime: SAnime): Long = c.library.getOrInsert(sourceId, anime)

    private companion object {
        const val MIN_FOUND = 8
        const val MAX_PAGES_PER_LOAD = 3
    }
}
