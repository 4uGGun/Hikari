package app.hikari.ui.player

import eu.kanade.tachiyomi.network.SourceRequestScope
import app.hikari.AppContainer
import app.hikari.catalog.CatalogMatcher
import app.hikari.catalog.Shikimori
import app.hikari.data.AppSettings
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.fetchTypeInt
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.data.toSEpisode
import app.hikari.search.TitleMatcher
import app.hikari.sora.SoraSource
import app.hikari.sources.HikariSource
import app.hikari.ui.browse.languageEnabled
import app.hikari.ui.details.SourceFinder
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore

/** The current source is already in PlayerState. Search only the other enabled sources. */
internal fun includerProviders(
    sources: List<AnimeCatalogueSource>, currentId: Long, settings: AppSettings, only: Set<Long>? = null,
): List<AnimeCatalogueSource> {
    val pins = settings.pinnedIds.withIndex().associate { it.value to it.index }
    return sources.filter {
        it.id != currentId && (only == null || it.id in only) && it.id.toString() !in settings.hiddenSources &&
            (it.id in pins || languageEnabled(it.lang, settings.languages))
    }.distinctBy { it.id }.sortedWith(
        compareBy<AnimeCatalogueSource> { pins[it.id] ?: Int.MAX_VALUE }.thenBy { it.name.lowercase() }.thenBy { it.id },
    )
}

/** A manual link can outlive a page selection. Only use rows matching this title and season. */
internal fun knownIncluderEntries(
    rows: List<AnimeEntity>, currentTitle: String, catalogTitle: String,
): Map<Long, List<AnimeEntity>> {
    val keys = TitleMatcher.keys(currentTitle) + TitleMatcher.keys(catalogTitle)
    return rows.filter {
        it.fetchType == AnimeEntity.FETCH_EPISODES && it.url.isNotBlank() && CatalogMatcher.matches(it.title, keys)
    }.sortedByDescending { it.lastUpdate }.groupBy { it.source }
}

internal data class IncluderEntry(val url: String, val episodes: List<SEpisode>)

/** One episode only. Room stores the title and episode references, not playable stream URLs. */
internal class IncluderSearch(
    private val c: AppContainer, scope: CoroutineScope, private val state: PlayerState,
    catalog: AnimeEntity?, private val known: Map<Long, List<AnimeEntity>>,
) {
    private val finder = SourceFinder(c, scope)
    private val servers = Semaphore(5)
    private val externalId = catalog?.url?.let(Shikimori::idFromUrl)
    // All providers share this lookup and none waits for it when the details page already has the episode.
    private val details by lazy {
        scope.async(Dispatchers.IO) { externalId?.let { id -> includerAttempt(3_500) { c.shikimori.details(id) } } }
    }

    suspend fun find(source: AnimeCatalogueSource): List<IncluderChoice>? {
        val ep = state.episode ?: return emptyList()
        val cached = known[source.id].orEmpty().mapNotNull { entry ->
            val list = includerAttempt { c.library.episodeDao.forAnime(entry.id) } ?: return@mapNotNull null
            val candidates = if (state.playlist.size == 1 && list.size == 1) list else
                list.filter { ep.episodeNumber >= 0 && it.episodeNumber == ep.episodeNumber }
            IncluderEntry(entry.url, candidates.map { it.toSEpisode() })
        }
        return autoIncluderChoices(source, ep, state.playlist.size == 1, cached, servers) {
            val info = details.await()
            val stored = CatalogMatcher.Names.ofTitle(state.animeTitle)
            val names = info?.let {
                val catalogNames = CatalogMatcher.Names.of(it)
                catalogNames.copy(
                    russian = (catalogNames.russian + stored.russian).distinct(),
                    latin = (catalogNames.latin + stored.latin).distinct(),
                )
            } ?: stored
            val found = finder.findIn(source, names, externalId, info)
            if (found.error != null) null else includerEntries(source, found.matches, CatalogMatcher.keys(names))
        }
    }
}

/** SourceFinder already filtered the title. Never pick an arbitrary season from its page. */
internal suspend fun includerEntries(
    source: AnimeCatalogueSource, matches: List<SAnime>, keys: Set<String>,
): List<IncluderEntry>? {
    val entries = mutableListOf<IncluderEntry>()
    val seen = mutableSetOf<String>()
    var failed = false
    for (title in matches.distinctBy { it.safeUrl() }) {
        if (title.safeUrl().isNullOrBlank()) continue
        // Some Aniyomi extensions only return the fetch type in details, on an object without a URL.
        val detail = if (!title.initialized && title.fetchTypeInt() != AnimeEntity.FETCH_SEASONS &&
            source !is HikariSource && source !is SoraSource
        ) includerAttempt(5_000) { SourceRequestScope.withSource(source.id) { source.getAnimeDetails(title) } } else null
        val seasons = title.fetchTypeInt() == AnimeEntity.FETCH_SEASONS || detail?.fetchTypeInt() == AnimeEntity.FETCH_SEASONS
        val targets = if (seasons) {
            val list = includerAttempt { SourceRequestScope.withSource(source.id) { source.getSeasonList(title) } }
            if (list == null) failed = true
            list.orEmpty().filter { CatalogMatcher.matches(it.safeTitle().orEmpty(), keys) }
        } else listOf(title)
        for (target in targets) {
            val url = target.safeUrl()?.takeIf(String::isNotBlank) ?: continue
            if (!seen.add(url)) continue
            val episodes = includerAttempt { SourceRequestScope.withSource(source.id) { source.getEpisodeList(target) } }
            if (episodes == null) failed = true else entries += IncluderEntry(url, episodes)
        }
    }
    return if (failed && entries.isEmpty()) null else entries
}

/** Use the exact episode from the page before asking a provider to look the title up again. */
internal suspend fun autoIncluderChoices(
    source: AnimeCatalogueSource, current: EpisodeEntity, single: Boolean, cached: List<IncluderEntry>,
    servers: Semaphore, lookup: suspend () -> List<IncluderEntry>?,
): List<IncluderChoice>? {
    fun releases(entries: List<IncluderEntry>) = entries.flatMap { entry ->
        matchingEpisodes(current, single, entry.episodes)
            .filterNot { it.safeUrl().isNullOrBlank() }.map { entry.url to it }
    }

    val attempted = mutableSetOf<Pair<String, String?>>()
    val choices = mutableListOf<IncluderChoice>()
    var failed = false
    suspend fun collect(entries: List<IncluderEntry>) {
        for ((title, episode) in releases(entries)) {
            if (!attempted.add(title to episode.safeUrl())) continue
            currentCoroutineContext().ensureActive()
            val found = includerAttempt { loadIncluderChoices(source, title, episode, servers) }
            if (found == null) failed = true else choices += found
        }
    }
    collect(cached)
    // An expired episode reference may have been replaced. Never fetch the same release twice.
    if (choices.isEmpty()) collect(lookup() ?: return null)
    return if (failed && choices.isEmpty()) null else choices
}
