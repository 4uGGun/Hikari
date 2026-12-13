package app.hikari.ui.favorites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hikari.AppContainer
import app.hikari.catalog.ShikimoriAccount
import app.hikari.data.LibrarySort
import app.hikari.data.db.CategoryEntity
import app.hikari.data.db.LibraryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import app.hikari.catalog.Shikimori
import app.hikari.data.RatingSource
import app.hikari.data.db.AnimeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

enum class LibraryFilter(val title: String) { ALL("Без фильтра"), NEW("С новыми сериями"), STARTED("Начатые"), NOT_STARTED("Не начатые") }

/** The tab «Все». */
const val ALL_LISTS = -1L

/** The tab «Без списка»: titles of the library that are in no list. */
const val NO_LIST = 0L

/** The hidden tab «Все» in [app.hikari.data.AppSettings.libraryHiddenTabs]. */
const val TAB_ALL = "all"

/** The hidden tab «Без списка». */
const val TAB_NONE = "none"

/**
 * How a hidden list is remembered: a Shikimori list by its status (the same after a sync or a restore from a
 * backup), an own list by its id.
 */
fun tabKey(category: CategoryEntity): String = category.status?.let { "status:" + it } ?: ("list:" + category.id)

/** A tab above the posters: «Все», a list, or «Без списка»; [key] — how it is hidden. */
data class ListTab(val id: Long, val name: String, val count: Int, val key: String, val own: Boolean = false)

data class FavoritesState(
    val loading: Boolean = true,
    val items: List<LibraryItem> = emptyList(),
    val total: Int = 0,
    val sort: LibrarySort = LibrarySort.RECENT,
    val filter: LibraryFilter = LibraryFilter.ALL,
    val updating: Boolean = false,
    val updateProgress: Float = 0f,
    val tabs: List<ListTab> = emptyList(),
    val list: Long = ALL_LISTS,
    val categories: List<CategoryEntity> = emptyList(),
    /** animeId → the list it is in. */
    val listOf: Map<Long, Long> = emptyMap(),
    val syncing: Boolean = false,
    /** Logged into Shikimori.rip: the lists are synced. */
    val shikimori: Boolean = false,
    /** The search in the library; not blank — [items] are the titles found in the whole library, not in the tab. */
    val query: String = "",
    /** animeId → the score from «Оценка» in settings (sorting «По оценке»). */
    val scores: Map<Long, Double> = emptyMap(),
    /** Filtered and sorted titles for every visible library tab, used by the horizontal pager. */
    val itemsByTab: Map<Long, List<LibraryItem>> = emptyMap(),
)

internal fun List<LibraryItem>.libraryFiltered(mode: LibraryFilter): List<LibraryItem> = filter {
    when (mode) {
        LibraryFilter.ALL -> true
        LibraryFilter.NEW -> it.unseen > 0 && it.lastWatched > 0
        LibraryFilter.STARTED -> it.lastWatched > 0
        LibraryFilter.NOT_STARTED -> it.lastWatched == 0L
    }
}

internal fun List<LibraryItem>.librarySorted(sort: LibrarySort, scores: Map<Long, Double> = emptyMap()): List<LibraryItem> = when (sort) {
    LibrarySort.RECENT -> sortedWith(compareByDescending<LibraryItem> { it.lastWatched }.thenByDescending { it.anime.dateAdded })
    LibrarySort.TITLE -> sortedBy { it.anime.title.lowercase() }
    LibrarySort.ADDED -> sortedByDescending { it.anime.dateAdded }
    LibrarySort.UNSEEN -> sortedByDescending { it.unseen }
    // Without a score — at the end, by title.
    LibrarySort.SCORE -> sortedWith(compareByDescending<LibraryItem> { scores[it.anime.id] ?: -1.0 }.thenBy { it.anime.title.lowercase() })
}

/** Lower case, «ё» as «е», punctuation as spaces: «Re:Zero» is found by «re zero», «Ёсуга» by «есуга». */
internal fun searchKey(text: String): String = buildString(text.length) {
    for (ch in text.lowercase()) {
        append(
            when {
                ch == 'ё' -> 'е'
                ch.isLetterOrDigit() -> ch
                else -> ' '
            },
        )
    }
}

/** Titles with every word of [query] in the name («rezero» finds «Re:Zero» too); a blank query keeps all. */
internal fun List<LibraryItem>.librarySearch(query: String): List<LibraryItem> {
    val words = searchKey(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return filter { item ->
        val name = searchKey(item.anime.title)
        val joined = name.replace(" ", "")
        words.all { it in name || it in joined }
    }
}

/** The titles of the tab [id]; [known] — the ids of the lists that exist. */
internal fun List<LibraryItem>.inList(id: Long, listOf: Map<Long, Long>, known: Set<Long>): List<LibraryItem> = when (id) {
    ALL_LISTS -> this
    NO_LIST -> filter { item -> listOf[item.anime.id]?.takeIf { it in known } == null }
    else -> filter { listOf[it.anime.id] == id }
}

/**
 * «Все», then the lists in the user's order: empty Shikimori lists stay out of the way, own lists are always there.
 * «Без списка» comes last, only when it isn't the same as «Все». Tabs in [hidden] are left out; with every tab
 * hidden «Все» stays — otherwise there would be nothing to show.
 */
internal fun listTabs(
    items: List<LibraryItem>,
    categories: List<CategoryEntity>,
    listOf: Map<Long, Long>,
    selected: Long,
    hidden: Set<String> = emptySet(),
): List<ListTab> {
    val known = categories.mapTo(HashSet()) { it.id }
    val counts = HashMap<Long, Int>()
    var none = 0
    for (item in items) {
        val id = listOf[item.anime.id]?.takeIf { it in known }
        if (id == null) none++ else counts[id] = (counts[id] ?: 0) + 1
    }
    val tabs = buildList {
        add(ListTab(ALL_LISTS, "Все", items.size, TAB_ALL))
        for (c in categories) {
            val n = counts[c.id] ?: 0
            if (n > 0 || c.own || c.id == selected) add(ListTab(c.id, c.name, n, tabKey(c), own = c.own))
        }
        if ((none > 0 && none < items.size) || selected == NO_LIST) add(ListTab(NO_LIST, "Без списка", none, TAB_NONE))
    }
    if (hidden.isEmpty()) return tabs
    return tabs.filter { it.key !in hidden }.ifEmpty { tabs.take(1) }
}

class FavoritesViewModel(private val c: AppContainer) : ViewModel() {
    private val filter = MutableStateFlow(LibraryFilter.ALL)
    private val list = MutableStateFlow(ALL_LISTS)
    private val query = MutableStateFlow("")
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val lists = combine(c.library.categoryDao.observeAll(), c.library.categoryDao.observeLinks()) { cats, links ->
        cats to links.associate { it.animeId to it.categoryId }
    }
    private val sync = combine(c.listSync.running, c.shikimoriAccount.user) { running, user -> running to (user != null) }
    private val scores = MutableStateFlow<Map<Long, Double>>(emptyMap())
    private val pick = combine(list, query, scores) { selected, q, sc -> Triple(selected, q, sc) }
    private val extra = combine(lists, pick, sync) { l, p, s -> Triple(l, p, s) }

    val state: StateFlow<FavoritesState> = combine(
        c.library.animeDao.observeLibrary(),
        c.settings.state,
        filter,
        c.updater.progress,
        extra,
    ) { lib, settings, f, upd, more ->
        val (l, p, s) = more
        val (wanted, q, sc) = p
        val (cats, listOf) = l
        val tabs = listTabs(lib, cats, listOf, wanted, settings.libraryHiddenTabs)
        // A hidden tab can't stay open: the first one that's left is shown instead.
        val selected = tabs.firstOrNull { it.id == wanted }?.id ?: tabs.first().id
        val known = cats.mapTo(HashSet()) { it.id }
        // The search looks through the whole library, hidden tabs included.
        val byTab = tabs.associate { tab ->
            tab.id to (if (q.isBlank()) lib.inList(tab.id, listOf, known) else lib.librarySearch(q))
                .libraryFiltered(f)
                .librarySorted(settings.librarySort, sc)
        }
        val shown = byTab[selected].orEmpty()
        FavoritesState(
            loading = false,
            items = shown.libraryFiltered(f).librarySorted(settings.librarySort, sc),
            total = lib.size,
            sort = settings.librarySort,
            filter = f,
            updating = upd != null,
            updateProgress = upd ?: 0f,
            tabs = tabs,
            list = selected,
            categories = cats,
            listOf = listOf,
            syncing = s.first,
            shikimori = s.second,
            query = q,
            scores = sc,
            itemsByTab = byTab,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FavoritesState())

    init {
        viewModelScope.launch {
            c.library.ensureCategories()
            sync(manual = false)
        }
        loadScores()
    }

    /** animeId → the own Shikimori score, for the corner of the posters. */
    val myScores: StateFlow<Map<Long, Int>> = combine(c.library.animeDao.observeLibrary(), c.myScores.state) { lib, mine -> lib to mine }
        .mapLatest { (lib, mine) ->
            if (mine.isEmpty()) return@mapLatest emptyMap()
            withContext(Dispatchers.IO) {
                buildMap { for (item in lib) malIdOf(item.anime)?.let { mine[it] }?.let { put(item.anime.id, it) } }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** «По оценке»: scores of the library from the chosen site; a big library is filled in gradually. */
    private fun loadScores() {
        viewModelScope.launch {
            combine(c.library.animeDao.observeLibrary(), c.settings.state) { lib, s ->
                if (s.librarySort == LibrarySort.SCORE) ScoreRequest(lib.map { it.anime }, s.scoreSource) else null
            }
                .distinctUntilChanged { a, b -> a?.source == b?.source && a?.ids == b?.ids }
                .collectLatest { request ->
                    if (request == null) return@collectLatest
                    val pairs = withContext(Dispatchers.IO) { request.entries.mapNotNull { a -> malIdOf(a)?.let { a.id to it } } }
                    try {
                        c.external.scoresFor(pairs.map { it.second }, request.source) { byMal ->
                            scores.value = buildMap { for ((animeId, mal) in pairs) byMal[mal]?.let { put(animeId, it) } }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        app.hikari.util.Diag.w("Favorites", "Оценки: " + e.message)
                    }
                }
        }
    }

    /** Shikimori ids are MyAnimeList ids: the catalogue entry itself or the one a source entry is linked to. */
    private suspend fun malIdOf(a: AnimeEntity): Long? {
        if (a.source == Shikimori.SOURCE_ID) return Shikimori.idFromUrl(a.url)
        val catalog = a.catalogId?.let { c.library.animeDao.get(it) } ?: return null
        return Shikimori.idFromUrl(catalog.url)
    }

    fun setFilter(f: LibraryFilter) {
        filter.value = f
    }

    fun setList(id: Long) {
        list.value = id
    }

    fun setQuery(q: String) {
        query.value = q
    }

    /** [key] — [TAB_ALL], [TAB_NONE] or [tabKey]; the titles stay in the library either way. */
    fun setTabHidden(key: String, hidden: Boolean) {
        c.settings.setLibraryTabHidden(key, hidden)
    }

    fun setSort(s: LibrarySort) = c.settings.setLibrarySort(s)

    /** Checks every favourite for new episodes (the same check as in «Уведомления») and syncs the lists with Shikimori.rip. */
    fun updateLibrary() {
        if (c.shikimoriAccount.loggedIn && !c.listSync.running.value) viewModelScope.launch { sync(manual = true) }
        if (c.updater.progress.value != null) return
        viewModelScope.launch {
            val result = c.updater.update() ?: return@launch
            _messages.send(result.message)
        }
    }

    private suspend fun sync(manual: Boolean) {
        try {
            val report = if (manual) c.listSync.sync() else c.listSync.syncIfStale()
            report?.message?.let { _messages.send(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Opening the tab offline shouldn't nag; the button says what went wrong.
            if (manual) _messages.send(ShikimoriAccount.TITLE + ": не удалось синхронизировать списки — " + (e.message ?: "ошибка сети"))
        }
    }

    /** Long press → another list. */
    fun move(item: LibraryItem, categoryId: Long) {
        viewModelScope.launch {
            c.listSync.putInList(item.anime.id, categoryId)
            val name = c.library.categoryDao.get(categoryId)?.name ?: return@launch
            _messages.send("«" + item.anime.title + "» → " + name)
        }
    }

    /** Moves selected titles to one list; using the sync layer also adds them to the library when needed. */
    fun moveMany(animeIds: List<Long>, categoryId: Long) {
        if (animeIds.isEmpty()) return
        viewModelScope.launch {
            animeIds.distinct().forEach { c.listSync.putInList(it, categoryId) }
            val name = c.library.categoryDao.get(categoryId)?.name ?: return@launch
            _messages.send("${animeIds.distinct().size} ${app.hikari.util.plural(animeIds.distinct().size, "тайтл", "тайтла", "тайтлов")} → $name")
        }
    }

    fun remove(item: LibraryItem) {
        viewModelScope.launch {
            c.listSync.unfavorite(item.anime.id)
            _messages.send("«" + item.anime.title + "» убран из библиотеки")
        }
    }

    /** Removes each selected title from the library and its synced list. */
    fun removeMany(animeIds: List<Long>) {
        val ids = animeIds.distinct()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { c.listSync.unfavorite(it) }
            _messages.send("Убрано из библиотеки: ${ids.size}")
        }
    }

    suspend fun createList(name: String): Long = c.listSync.createList(name)
}

private class ScoreRequest(val entries: List<AnimeEntity>, val source: RatingSource) {
    val ids: List<Long> = entries.map { it.id }
}
