package app.hikari.ui.home

import kotlinx.coroutines.flow.collectLatest
import app.hikari.data.RatingSource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.LibraryPick
import app.hikari.data.db.CategoryEntity
import app.hikari.data.observeLibraryMarks
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import app.hikari.catalog.Shikimori
import app.hikari.data.HistoryTitle
import app.hikari.data.continueTarget
import app.hikari.data.observeHistoryTitles
import app.hikari.data.sortedForWatching
import app.hikari.util.Diag
import app.hikari.util.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ContinueItem(
    /** The source entry the episode belongs to. */
    val animeId: Long,
    val episodeId: Long,
    val title: String,
    val episodeTitle: String,
    val cover: String?,
    val sourceId: Long,
    val progress: Float,
    val positionMs: Long,
    val durationMs: Long,
    val isNext: Boolean,
    /** The page to open: the Shikimori entry that uses [animeId] as its source, or [animeId] itself. */
    val ownerId: Long = animeId,
)

/** One page after another of the Shikimori catalogue. */
data class FeedState(
    val items: List<CatalogAnime> = emptyList(),
    val page: Int = 0,
    val hasNext: Boolean = true,
    val loading: Boolean = false,
    val error: String? = null,
)

data class HomeState(
    val continueItems: List<ContinueItem> = emptyList(),
    val filter: CatalogFilter = CatalogFilter(),
    val feed: FeedState = FeedState(loading = true),
    /** Urls of Shikimori titles in «Избранное». */
    val favoriteUrls: Set<String> = emptySet(),
    val mirror: String = Shikimori.DEFAULT_MIRROR,
    /** 18+ is switched on: adult genres are offered in the filters. */
    val adult: Boolean = false,
    /** Catalogue id → the score of the site chosen in «Оценка» (not Shikimori); posters show it once loaded. */
    val scores: Map<Long, Double> = emptyMap(),
    /** The lists of «Избранное», for the «Моя библиотека» filters. */
    val lists: List<CategoryEntity> = emptyList(),
)

/** What the feed is loaded for: a change of any part starts it from the first page. */
private data class FeedKey(val filter: CatalogFilter, val censored: Boolean, val library: LibraryPick?)

/**
 * «Продолжить просмотр»: one card per title (whatever sources its episodes came from) — the last episode,
 * or the next one when it was finished.
 */
internal fun continueItems(c: AppContainer, limit: Int = 20): Flow<List<ContinueItem>> =
    c.library.observeHistoryTitles(400).map { titles ->
        val markPercent = c.settings.current.markSeenPercent / 100f
        val out = ArrayList<ContinueItem>(limit)
        for (t in titles) {
            if (out.size >= limit) break
            t.toContinueItem(c, markPercent)?.let(out::add)
        }
        out
    }

private suspend fun HistoryTitle.toContinueItem(c: AppContainer, markPercent: Float): ContinueItem? {
    val target = c.library.continueTarget(this, markPercent) ?: return null
    val isNext = target.id != last.id
    return ContinueItem(
        animeId = target.animeId,
        episodeId = target.id,
        title = title,
        episodeTitle = target.name,
        cover = cover,
        sourceId = coverSource,
        progress = if (isNext) 0f else target.progress,
        positionMs = if (isNext) 0 else target.lastPositionMs,
        durationMs = if (isNext) 0 else target.durationMs,
        isNext = isNext,
        ownerId = ownerId,
    )
}

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    private val feed = MutableStateFlow(FeedState(loading = true))
    private var feedJob: Job? = null
    private var feedKey: FeedKey? = null
    private var opening = false

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    /** Scores of the feed from the site of «Оценка», filled in as they come. */
    private val siteScores = MutableStateFlow<Map<Long, Double>>(emptyMap())

    private val library = combine(
        c.library.animeDao.observeFavoriteUrls(Shikimori.SOURCE_ID),
        c.library.categoryDao.observeAll(),
    ) { favorites, lists -> favorites to lists }

    val state: StateFlow<HomeState> = combine(
        continueItems(c),
        feed,
        c.settings.state,
        library,
        siteScores,
    ) { cont, f, settings, (favorites, lists), scores ->
        HomeState(
            continueItems = cont,
            filter = settings.homeFilter,
            feed = f,
            favoriteUrls = favorites.toSet(),
            mirror = settings.shikimoriMirror,
            adult = settings.showNsfw,
            scores = if (settings.scoreSource == RatingSource.SHIKIMORI) emptyMap() else scores,
            lists = lists,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeState(filter = c.settings.current.homeFilter))

    init {
        // «Оценка» is MyAnimeList, AniList or the average: the posters of the feed get its scores.
        viewModelScope.launch {
            combine(feed.map { f -> f.items.map { it.id } }.distinctUntilChanged(), c.settings.state.map { it.scoreSource }.distinctUntilChanged()) { ids, source -> ids to source }
                .collectLatest { (ids, source) ->
                    if (source == RatingSource.SHIKIMORI || ids.isEmpty()) return@collectLatest
                    runCatching {
                        c.external.scoresFor(ids, source) { got -> siteScores.update { it + got } }
                    }
                }
        }
        // A new filter (or the 18+ switch) starts the feed from the first page; with «Моя библиотека» in the filter,
        // so does a title moved to another list or watched: only when that changes which titles the filter passes.
        viewModelScope.launch {
            c.settings.state
                .map { it.homeFilter to !it.showNsfw }
                .distinctUntilChanged()
                .flatMapLatest { (filter, censored) ->
                    if (!filter.hasLibrary) {
                        flowOf(FeedKey(filter, censored, null))
                    } else {
                        combine(c.library.observeLibraryMarks(), c.library.categoryDao.observeAll()) { marks, lists ->
                            FeedKey(filter, censored, filter.libraryPick(marks, lists.mapTo(HashSet()) { it.id }))
                        }
                    }
                }
                .distinctUntilChanged()
                .collect { key ->
                    feedKey = key
                    reload()
                }
        }
    }

    private fun reload() {
        feedJob?.cancel()
        feed.value = FeedState(loading = true)
        load(1)
    }

    /** Called when the grid is scrolled close to the end. */
    fun loadMore() {
        val f = feed.value
        if (f.loading || !f.hasNext || f.error != null) return
        load(f.page + 1)
    }

    fun retry() {
        val f = feed.value
        if (f.loading) return
        if (f.items.isEmpty()) reload() else load(f.page + 1)
    }

    fun refresh() = reload()

    private fun load(page: Int) {
        val (filter, censored, library) = feedKey ?: return
        val ids = library?.include
        feed.update { it.copy(loading = true, error = null) }
        feedJob = viewModelScope.launch {
            try {
                // Episode length and count are checked on the loaded pages: a few more pages are loaded
                // when too little of one passes.
                var last = page
                // «Одиночный фильм»: the films that pass the first check are looked up in their franchises.
                suspend fun passing(items: List<CatalogAnime>): List<CatalogAnime> {
                    val local = items.filter { filter.matchesLocally(it, library) }
                    if (!filter.standaloneMovie) return local
                    val alone = c.shikimori.standaloneMovies(local)
                    return local.filter { it.id in alone }
                }
                var result = c.shikimori.list(filter, last, censored, ids = ids)
                val found = passing(result.items).toMutableList()
                while (filter.hasLocalChecks && result.hasNext && found.size < LOCAL_MIN_ITEMS && last - page < LOCAL_MAX_PAGES) {
                    last++
                    result = c.shikimori.list(filter, last, censored, ids = ids)
                    found += passing(result.items)
                }
                feed.update { cur ->
                    val items = if (page == 1) {
                        found.distinctBy { it.id }
                    } else {
                        val seen = cur.items.mapTo(HashSet()) { it.id }
                        cur.items + found.filter { seen.add(it.id) }
                    }
                    FeedState(items = items, page = last, hasNext = result.hasNext, loading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diag.w(TAG, "page $page: ${e.message}")
                feed.update { it.copy(loading = false, error = e.readableMessage()) }
            }
        }
    }

    fun setListing(listing: CatalogListing) {
        val f = c.settings.current.homeFilter
        if (f.listing != listing) c.settings.setHomeFilter(f.withListing(listing))
    }

    fun setFilter(filter: CatalogFilter) = c.settings.setHomeFilter(filter.applied())

    /** Opens the Shikimori page of [item] (creates the local entry on first open). */
    fun open(item: CatalogAnime, onOpened: (Long) -> Unit) {
        if (opening) return
        opening = true
        viewModelScope.launch {
            try {
                onOpened(c.library.getOrInsert(Shikimori.SOURCE_ID, item.toSAnime()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _messages.send(e.readableMessage())
            } finally {
                opening = false
            }
        }
    }

    fun removeFromContinue(animeId: Long) = viewModelScope.launch {
        c.library.episodeDao.removeAnimeFromHistory(animeId)
    }

    private companion object {
        const val TAG = "Home"
        const val LOCAL_MIN_ITEMS = 12
        const val LOCAL_MAX_PAGES = 4
    }
}
