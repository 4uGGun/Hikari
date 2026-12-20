package app.hikari.player

import app.hikari.AppContainer
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogMatcher
import app.hikari.catalog.CatalogOrder
import app.hikari.catalog.LibraryPick
import app.hikari.catalog.Shikimori
import app.hikari.data.ShortsTitleMode
import app.hikari.data.fetchTypeInt
import app.hikari.data.observeLibraryMarks
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.data.db.AnimeEntity
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.network.SourceRequestScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random

internal fun shortsCatalogFilter(mode: ShortsTitleMode): CatalogFilter = when (mode) {
    ShortsTitleMode.ONGOING -> CatalogFilter(listing = CatalogListing.ONGOING)
    ShortsTitleMode.BEST -> CatalogFilter(listing = CatalogListing.TOP, minScore = 7)
    ShortsTitleMode.RANDOM -> CatalogFilter(listing = CatalogListing.POPULAR, order = CatalogOrder.RANDOM,
        statuses = setOf("ongoing", "released"))
}

private val unplayableKinds = setOf("music", "cm", "pv")
private val playableShortsStatuses = setOf("ongoing", "released", "latest")
private val tvKinds = setOf("tv", "tv_13", "tv_24", "tv_48")

/** The title-mode chip owns the listing. Explicit sort changes the catalogue sample, not the
 * shuffled playback order. No filter can widen the mode to unaired/non-video titles. */
internal fun shortsCatalogFilter(mode: ShortsTitleMode, selected: CatalogFilter): CatalogFilter? {
    val base = shortsCatalogFilter(mode)
    val advanced = selected.applied()
    if (advanced.genres.any { it in advanced.excludedGenres } ||
        advanced.demographic?.let { it in advanced.excludedGenres } == true ||
        advanced.requestKinds.let { it.isNotEmpty() && it.all(unplayableKinds::contains) }) return null
    // The ongoing mode fixes its own status. Remember the user's other status picks
    // intact for Best/Random rather than turning a hidden prior "released" into an empty feed.
    val statuses = if (mode == ShortsTitleMode.ONGOING || advanced.statuses.isEmpty()) base.statuses
    else (advanced.statuses intersect playableShortsStatuses).takeIf { it.isNotEmpty() } ?: return null
    return advanced.copy(
        listing = base.listing,
        order = advanced.order.takeUnless { it == CatalogOrder.DEFAULT } ?: base.order,
        statuses = statuses,
        minScore = listOfNotNull(advanced.minScore, base.minScore).maxOrNull(),
    )
}

internal fun isEligibleShortsTitle(title: CatalogAnime, mode: ShortsTitleMode): Boolean {
    if (title.id <= 0L || title.title.isBlank() || title.kind in unplayableKinds) return false
    return when (mode) {
        ShortsTitleMode.ONGOING -> title.status == "ongoing"
        ShortsTitleMode.BEST -> title.status in setOf("released", "ongoing") && title.score.isFinite() && title.score >= 7.0
        ShortsTitleMode.RANDOM -> title.status in setOf("released", "ongoing")
    }
}

private fun CatalogFilter.matchesShortsLocally(title: CatalogAnime, library: LibraryPick?): Boolean {
    val status = title.status
    // "latest" is a catalogue query for recently released titles, not a row status.
    if (statuses.isNotEmpty() && status !in statuses && !(status == "released" && "latest" in statuses)) return false
    if (minScore?.let { !title.score.isFinite() || title.score < it } == true) return false
    val requestedKinds = requestKinds
    if (requestedKinds.isNotEmpty() && title.kind !in requestedKinds &&
        !(title.kind == "tv" && requestedKinds.any(tvKinds::contains))) return false
    if ((durationFrom != null || durationTo != null) && (title.duration ?: 0) <= 0) return false
    return matchesLocally(title, library)
}

internal data class ShortsCatalogPool(val candidates: List<ShortsCandidate>, val catalogAnswered: Boolean)

internal suspend fun findShortsInCatalog(
    container: AppContainer,
    mode: ShortsTitleMode,
    sources: List<AnimeCatalogueSource>,
    pinnedSourceIds: List<Long>,
    censored: Boolean,
    excludedMalIds: Set<Long>,
    random: Random,
    filter: CatalogFilter = CatalogFilter(),
): ShortsCatalogPool = withContext(Dispatchers.IO) {
    if (sources.isEmpty()) return@withContext ShortsCatalogPool(emptyList(), catalogAnswered = false)
    // The local-library filters use the same Shikimori IDs and list rules as Home.
    // Failing to obtain marks must not become an unrestricted catalogue request.
    val libraryPick = if (filter.hasLibrary) {
        val library = container.library
        val (marks, knownLists) = limited(3_000L) {
            combine(library.observeLibraryMarks(), library.categoryDao.observeAll()) { marks, lists ->
                marks to lists.mapTo(HashSet()) { it.id }
            }.first()
        } ?: return@withContext ShortsCatalogPool(emptyList(), catalogAnswered = false)
        filter.libraryPick(marks, knownLists)
    } else null
    val byId = sources.associateBy { it.id }
    discoverShortsEpisodes(
        mode = mode, sourceIds = byId.keys.toList(), pinnedSourceIds = pinnedSourceIds,
        excludedMalIds = excludedMalIds, random = random, filter = filter, libraryPick = libraryPick,
        confirmStandalone = container.shikimori::standaloneMovies,
        list = { query, page, limit ->
            val ids = libraryPick?.include?.minus(libraryPick.exclude)
            container.shikimori.list(query, page, censored = censored, limit = limit, ids = ids).items
        },
        search = { sourceId, query ->
            val source = byId.getValue(sourceId)
            SourceRequestScope.withSource(source.id) { source.getSearchAnime(1, query, source.getFilterList()).animes }
        },
        episodes = { sourceId, anime ->
            val source = byId.getValue(sourceId)
            SourceRequestScope.withSource(source.id) { source.getEpisodeList(anime) }
        },
        sourceLanguage = { byId.getValue(it).lang },
        save = save@{ catalog, source, anime, episode ->
            val library = container.library
            val url = anime.safeUrl() ?: return@save null
            val animeId = library.animeDao.find(source, url)?.id ?: library.getOrInsert(source, anime)
            val row = library.animeDao.get(animeId) ?: return@save null
            if (row.catalogId != null &&
                library.animeDao.get(row.catalogId)?.url?.let(Shikimori::idFromUrl) != catalog.id
            ) return@save null
            val videoEpisode = library.cacheShortsEpisode(animeId, episode) ?: return@save null
            val owner = row.catalogId?.let { library.animeDao.get(it) }
                ?: library.animeDao.find(Shikimori.SOURCE_ID, catalog.url)
            ShortsCandidate(sourceId = source, animeId = animeId, episodeId = videoEpisode.id,
                titleId = owner?.id ?: animeId, animeTitle = catalog.title,
                episodeTitle = videoEpisode.name, coverUrl = catalog.posterLarge ?: catalog.poster ?: row.thumbnailUrl,
                libraryAnimeId = owner?.id ?: animeId, catalogMalId = catalog.id, inLibrary = owner?.favorite ?: row.favorite)
        },
    )
}

/**
 * Discover a bounded slice of the existing catalogue on installed sources.
 * The catalogue supplies titles only. An exact source match with a reported episode is required.
 * Results completed before the deadline are retained; slow or unrelated providers do not block fallback.
 */
internal suspend fun discoverShortsEpisodes(
    mode: ShortsTitleMode,
    sourceIds: List<Long>,
    pinnedSourceIds: List<Long>,
    excludedMalIds: Set<Long> = emptySet(),
    random: Random = Random.Default,
    list: suspend (CatalogFilter, page: Int, limit: Int) -> List<CatalogAnime>,
    search: suspend (sourceId: Long, query: String) -> List<SAnime>,
    episodes: suspend (sourceId: Long, anime: SAnime) -> List<SEpisode>,
    sourceLanguage: (Long) -> String,
    save: suspend (CatalogAnime, Long, SAnime, SEpisode) -> ShortsCandidate?,
    filter: CatalogFilter = CatalogFilter(),
    libraryPick: LibraryPick? = null,
    confirmStandalone: suspend (List<CatalogAnime>) -> Set<Long> = { emptySet() },
): ShortsCatalogPool {
    if (sourceIds.isEmpty()) return ShortsCatalogPool(emptyList(), catalogAnswered = false)
    if (libraryPick?.include?.none { it !in libraryPick.exclude } == true)
        return ShortsCatalogPool(emptyList(), catalogAnswered = true)
    val query = shortsCatalogFilter(mode, filter) ?: return ShortsCatalogPool(emptyList(), catalogAnswered = true)
    // A strict query can match only the first page; don't start it on a random later page.
    // On refill inspect a small bounded range for unseen matches rather than widening the filter.
    val explicit = filter.activeCount > 0
    var page = if (explicit || query.order == CatalogOrder.RANDOM) 1 else random.nextInt(1, 4)
    val picked = linkedMapOf<Long, CatalogAnime>()
    var answered = false
    var verificationUnavailable = false
    withTimeoutOrNull(7_500L) {
        repeat(if (explicit) MAX_FILTER_PAGES else 1) {
            val catalog = limited(5_000L) { list(query, page, CATALOG_ROWS) } ?: return@withTimeoutOrNull
            answered = true
            val local = catalog.asSequence().take(CATALOG_ROWS)
                .filter { it.id !in excludedMalIds && isEligibleShortsTitle(it, mode) && query.matchesShortsLocally(it, libraryPick) }
                .distinctBy { it.id }.filterNot { it.id in picked }.toList()
            val passed = if (query.standaloneMovie && local.isNotEmpty()) {
                val verified = limited(3_000L) { confirmStandalone(local) }
                if (verified == null) verificationUnavailable = true
                local.filter { it.id in verified.orEmpty() }
            } else local
            passed.forEach { picked[it.id] = it }
            if (picked.size >= MAX_TITLES || catalog.size < CATALOG_ROWS) return@withTimeoutOrNull
            page++
        }
    }
    val choices = picked.values.shuffled(random).take(MAX_TITLES).map { it to random.nextLong() }
    val complete = ConcurrentLinkedQueue<Pair<Int, ShortsCandidate>>()
    val claimed = ConcurrentHashMap.newKeySet<Pair<Long, String>>()
    val permits = Semaphore(MAX_CONCURRENT)
    val ranks = pinnedSourceIds.withIndex().associate { it.value to it.index }
    withTimeoutOrNull(12_000L) {
        coroutineScope {
            choices.mapIndexed { index, (catalogTitle, seed) ->
                async {
                    permits.withPermit {
                        val pick = Random(seed)
                        val names = CatalogMatcher.Names.of(catalogTitle)
                        val keys = CatalogMatcher.keys(names)
                        if (keys.isEmpty()) return@withPermit
                        val sources = sourceIds.distinct().shuffled(pick)
                            .sortedBy { ranks[it] ?: Int.MAX_VALUE }.take(MAX_SOURCE_TRIES)
                        for (source in sources) {
                            val hit = CatalogMatcher.queries(sourceLanguage(source), names, max = 2).firstNotNullOfOrNullSuspend { query ->
                                limited(2_800L) { search(source, query) }?.asSequence()?.take(MAX_SEARCH_ROWS)
                                    ?.firstOrNull { anime ->
                                        val url = anime.safeUrl()
                                        val title = anime.safeTitle()
                                        url != null && isUsableShortsReference(url) && !title.isNullOrBlank() &&
                                            anime.fetchTypeInt() == AnimeEntity.FETCH_EPISODES && CatalogMatcher.matches(title, keys)
                                    }
                            } ?: continue
                            val sourceUrl = source to (hit.safeUrl() ?: continue)
                            if (!claimed.add(sourceUrl)) continue
                            try {
                                val available = limited(3_000L) { episodes(source, hit) }.orEmpty().asSequence()
                                    .take(MAX_EPISODE_ROWS).filter { row -> row.safeUrl()?.let(::isUsableShortsReference) == true }
                                    .distinctBy { it.safeUrl() }.toList()
                                val episode = available.randomOrNull(pick) ?: continue
                                val cached = limited(1_500L) { save(catalogTitle, source, hit, episode) } ?: continue
                                complete += index to cached
                                return@withPermit
                            } finally {
                                // Keep the accepted key only after a real episode was cached.
                                if (complete.none { it.first == index }) claimed.remove(sourceUrl)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }
    return ShortsCatalogPool(complete.toList().sortedBy { it.first }.map { it.second },
        catalogAnswered = answered && (picked.isNotEmpty() || !verificationUnavailable))
}

private suspend fun List<String>.firstNotNullOfOrNullSuspend(block: suspend (String) -> SAnime?): SAnime? {
    for (query in this) block(query)?.let { return it }
    return null
}

private suspend fun <T> limited(timeoutMs: Long, block: suspend () -> T): T? =
    withTimeoutOrNull(timeoutMs) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

private fun isUsableShortsReference(url: String): Boolean =
    url.isNotBlank() && url.length <= 8_192 && url.none(Char::isISOControl) && !ShortsFeed.isTorrentReference(url)

private const val CATALOG_ROWS = 18
private const val MAX_FILTER_PAGES = 3
private const val MAX_TITLES = 10
private const val MAX_SOURCE_TRIES = 3
private const val MAX_CONCURRENT = 3
private const val MAX_SEARCH_ROWS = 80
private const val MAX_EPISODE_ROWS = 10_000
