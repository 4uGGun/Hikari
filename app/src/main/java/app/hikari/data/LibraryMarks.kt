package app.hikari.data

import app.hikari.catalog.Shikimori
import app.hikari.data.db.AnimeCategoryEntity
import app.hikari.data.db.AnimeRef
import app.hikari.data.db.CategoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * What the user did with the titles of the Shikimori catalogue, by Shikimori id: for the «Моя библиотека» filters
 * of «Главная». A title favourited or watched in a source counts once it is linked to its Shikimori entry.
 */
data class LibraryMarks(
    /** Shikimori id → the list of «Избранное» it is in. */
    val lists: Map<Long, Long> = emptyMap(),
    /** In «Избранное» (in a list or without one). */
    val favorites: Set<Long> = emptySet(),
    /** At least one episode is in the history. */
    val started: Set<Long> = emptySet(),
    /** Every episode is watched (by the history, as in «Связанные»). */
    val completed: Set<Long> = emptySet(),
    /** The list that mirrors «Просмотрено» of Shikimori: the titles watched to the end count as in it too. */
    val completedList: Long? = null,
) {
    /**
     * [key] — a list of «Избранное» or one of [LibraryKeys]: whether the title [shikimoriId] is there.
     */
    fun has(shikimoriId: Long, key: Long): Boolean = when (key) {
        LibraryKeys.FAVORITES -> shikimoriId in favorites
        LibraryKeys.STARTED -> shikimoriId in started
        else -> lists[shikimoriId] == key || (key == completedList && shikimoriId in completed)
    }

    /** The Shikimori ids that are in [key]. */
    fun idsOf(key: Long): Set<Long> = when (key) {
        LibraryKeys.FAVORITES -> favorites
        LibraryKeys.STARTED -> started
        else -> buildSet {
            lists.forEach { (id, list) -> if (list == key) add(id) }
            if (key == completedList) addAll(completed)
        }
    }
}

/** The filters of «Моя библиотека» that are not lists of «Избранное» (those have positive ids). */
object LibraryKeys {
    /** «В избранном»: in any list, or in none. */
    const val FAVORITES = -1L

    /** «Начатые»: at least one episode watched. */
    const val STARTED = -2L
}

/**
 * Puts together [LibraryMarks]: [refs] — every local entry, [links] — the lists of the favourites, [history] — the
 * watch history by titles (its owner is the Shikimori entry when the title is known there).
 */
internal fun libraryMarks(
    refs: List<AnimeRef>,
    links: List<AnimeCategoryEntity>,
    lists: List<CategoryEntity>,
    history: List<HistoryTitle>,
): LibraryMarks {
    val byId = refs.associateBy { it.id }

    /** The Shikimori id of a local entry: its own for a catalogue entry, the one it is linked to for a source entry. */
    fun shikimoriId(localId: Long): Long? {
        val ref = byId[localId] ?: return null
        if (ref.source == Shikimori.SOURCE_ID) return Shikimori.idFromUrl(ref.url)
        val catalog = ref.catalogId?.let { byId[it] } ?: return null
        return if (catalog.source == Shikimori.SOURCE_ID) Shikimori.idFromUrl(catalog.url) else null
    }

    val listIds = lists.mapTo(HashSet()) { it.id }
    val inLists = HashMap<Long, Long>()
    links.forEach { link ->
        if (link.categoryId !in listIds) return@forEach
        val id = shikimoriId(link.animeId) ?: return@forEach
        // A title favourited both as its Shikimori page and in a source: the page's list wins.
        if (byId[link.animeId]?.source == Shikimori.SOURCE_ID || id !in inLists) inLists[id] = link.categoryId
    }
    val favorites = refs.asSequence().filter { it.favorite }.mapNotNull { shikimoriId(it.id) }.toHashSet()
    val started = HashSet<Long>()
    val completed = HashSet<Long>()
    history.forEach { t ->
        val id = shikimoriId(t.ownerId) ?: return@forEach
        if (t.seen > 0 || t.last.lastWatchedAt > 0) started += id
        if (t.total > 0 && t.seen >= t.total) completed += id
    }
    return LibraryMarks(
        lists = inLists,
        favorites = favorites + inLists.keys,
        started = started,
        completed = completed,
        completedList = lists.firstOrNull { it.status == "completed" }?.id,
    )
}

fun LibraryRepository.observeLibraryMarks(): Flow<LibraryMarks> = combine(
    animeDao.observeRefs(),
    categoryDao.observeLinks(),
    categoryDao.observeAll(),
    // Older titles too: the filters are about everything ever watched, not the last screens of «История».
    observeHistoryTitles(HISTORY_ROWS),
) { refs, links, lists, history -> libraryMarks(refs, links, lists, history) }.distinctUntilChanged()

/** Watched episodes looked at for «Начатые» and «Просмотрено». */
private const val HISTORY_ROWS = 5000
