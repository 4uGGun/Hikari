package app.hikari.ui.player

import app.hikari.catalog.CatalogMatcher
import app.hikari.data.AppSettings
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.fetchTypeInt
import app.hikari.data.safeName
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.sora.SoraSource
import app.hikari.sources.HikariSource
import app.hikari.ui.browse.languageEnabled
import app.hikari.ui.source.Listing
import app.hikari.util.episodeNumberText
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.sync.Semaphore

/** A manual choice is not limited to matches for the current title or episode. */
data class IncluderSource(
    val id: Long, val name: String, val lang: String,
    val supportsPopular: Boolean = false, val supportsLatest: Boolean = false,
)

enum class IncluderStep { Sources, Titles, Seasons, Episodes, Choices }

sealed interface IncluderRequest {
    data object Sources : IncluderRequest
    data class Select(val id: Long) : IncluderRequest
    data class Search(val query: String) : IncluderRequest
    data object Popular : IncluderRequest
    data object Latest : IncluderRequest
    data object More : IncluderRequest
    data class Title(val anime: SAnime) : IncluderRequest
    data class Episode(val episode: SEpisode) : IncluderRequest
    data object Back : IncluderRequest
    data object Cancel : IncluderRequest
    data object Retry : IncluderRequest
}

data class IncluderBrowser(
    val sources: List<IncluderSource> = emptyList(),
    val sourceId: Long? = null,
    val query: String = "",
    val listing: Listing = Listing.SEARCH,
    val titles: List<SAnime> = emptyList(),
    val title: SAnime? = null,
    val seasons: List<SAnime> = emptyList(),
    val season: SAnime? = null,
    val episodes: List<SEpisode> = emptyList(),
    val episode: SEpisode? = null,
    val choices: List<IncluderChoice> = emptyList(),
    val step: IncluderStep = IncluderStep.Sources,
    val loading: Boolean = false, val error: String? = null,
    val page: Int = 0, val hasNext: Boolean = false,
    val currentTitle: Boolean = false,
)

/** Only loading a particular source contacts it. Move other languages down, never unhide a hidden source. */
internal fun includerSources(
    sources: List<AnimeCatalogueSource>, currentId: Long, settings: AppSettings,
): List<IncluderSource> {
    val pins = settings.pinnedIds.withIndex().associate { it.value to it.index }
    return sources.filterNot { it.id.toString() in settings.hiddenSources }
        .sortedWith(compareByDescending<AnimeCatalogueSource> { it.id == currentId }
            .thenBy { pins[it.id] ?: Int.MAX_VALUE }
            .thenByDescending { languageEnabled(it.lang, settings.languages) }
            .thenBy { it.name.lowercase() }.thenBy { it.id })
        .map { src ->
            val popular = src !is SoraSource && (src as? HikariSource)?.supportsPopular != false
            IncluderSource(src.id, src.name, src.lang, popular, src.supportsLatest)
        }
}

internal fun IncluderBrowser.begin(request: IncluderRequest, animeTitle: String): IncluderBrowser? {
    fun listing(kind: Listing, q: String = "") = IncluderBrowser(
        sources = sources, sourceId = sourceId, query = q, listing = kind,
        step = IncluderStep.Titles, loading = true,
    )
    val ready = copy(loading = false, error = null)
    val selected = sources.find { it.id == sourceId }
    return when (request) {
        IncluderRequest.Sources -> IncluderBrowser(loading = true)
        IncluderRequest.Cancel -> IncluderBrowser(sources = sources)
        IncluderRequest.Back -> when (step) {
            IncluderStep.Sources, IncluderStep.Titles -> IncluderBrowser(sources = sources)
            IncluderStep.Seasons -> ready.copy(step = IncluderStep.Titles, title = null, seasons = emptyList())
            IncluderStep.Episodes -> if (season != null) {
                ready.copy(step = IncluderStep.Seasons, season = null, episodes = emptyList())
            } else ready.copy(step = IncluderStep.Titles, title = null, episodes = emptyList())
            IncluderStep.Choices -> ready.copy(step = IncluderStep.Episodes, episode = null, choices = emptyList())
        }
        IncluderRequest.Retry -> if (!loading && error != null) ready.copy(loading = true) else null
        is IncluderRequest.Select -> {
            val src = sources.find { it.id == request.id } ?: return null
            val q = CatalogMatcher.queries(src.lang, CatalogMatcher.Names.ofTitle(animeTitle)).firstOrNull()
                ?: animeTitle.trim()
            listing(Listing.SEARCH, q).copy(sourceId = src.id, currentTitle = true)
        }
        is IncluderRequest.Search -> if (selected == null || request.query.isBlank()) null
            else listing(Listing.SEARCH, request.query.trim())
        IncluderRequest.Popular -> if (selected?.supportsPopular == true) listing(Listing.POPULAR) else null
        IncluderRequest.Latest -> if (selected?.supportsLatest == true) listing(Listing.LATEST) else null
        IncluderRequest.More -> if (step == IncluderStep.Titles && hasNext && !loading) ready.copy(loading = true) else null
        is IncluderRequest.Title -> when {
            step == IncluderStep.Titles && request.anime in titles -> {
                val seasonsFirst = request.anime.fetchTypeInt() == AnimeEntity.FETCH_SEASONS
                ready.copy(step = if (seasonsFirst) IncluderStep.Seasons else IncluderStep.Episodes,
                    title = request.anime, loading = true)
            }
            step == IncluderStep.Seasons && request.anime in seasons ->
                ready.copy(step = IncluderStep.Episodes, season = request.anime, loading = true)
            else -> null
        }
        is IncluderRequest.Episode -> if (step == IncluderStep.Episodes && request.episode in episodes)
            ready.copy(episode = request.episode, step = IncluderStep.Choices, loading = true) else null
    }
}

private fun List<SAnime>.usableTitles() =
    filter { !it.safeUrl().isNullOrBlank() && !it.safeTitle().isNullOrBlank() }.distinctBy { it.safeUrl() }

internal suspend fun IncluderBrowser.fetch(
    src: AnimeCatalogueSource, current: EpisodeEntity, catalogMatch: suspend () -> SAnime? = { null },
): IncluderBrowser {
    require(src.id == sourceId)
    return when (step) {
        IncluderStep.Sources -> error("Выберите источник")
        IncluderStep.Titles -> {
            // Some packages know a release only by catalogue ID. A typed query never uses this shortcut.
            val direct = if (currentTitle && page == 0 && src is HikariSource && src.usesTorrents) {
                includerAttempt(5_000) { catalogMatch() }
            } else null
            val result = when {
                direct != null -> AnimesPage(listOf(direct), false)
                listing == Listing.POPULAR -> src.getPopularAnime(page + 1)
                listing == Listing.LATEST -> src.getLatestUpdates(page + 1)
                query.isBlank() -> AnimesPage(emptyList(), false)
                else -> src.getSearchAnime(page + 1, query, src.getFilterList())
            }
            val combined = (titles + result.animes).usableTitles()
            copy(titles = combined, page = page + 1, hasNext = result.hasNextPage && combined.size > titles.size)
        }
        IncluderStep.Seasons, IncluderStep.Episodes -> {
            val entry = requireNotNull(season ?: title)
            // Aniyomi extensions may only identify a seasons page when details are fetched.
            val detailed = if (season == null && !entry.initialized && src !is HikariSource && src !is SoraSource) {
                includerAttempt(5_000) { src.getAnimeDetails(entry) }
            } else null
            // Some Aniyomi extensions only fill the metadata on a fresh object (no URL/title).
            // Preserve the catalogue identity even if the details report a different page URL.
            val target = detailed?.takeIf { it.safeUrl() == entry.safeUrl() && !it.safeTitle().isNullOrBlank() } ?: entry
            if (season == null && (step == IncluderStep.Seasons || detailed?.fetchTypeInt() == AnimeEntity.FETCH_SEASONS ||
                    target.fetchTypeInt() == AnimeEntity.FETCH_SEASONS)) {
                copy(step = IncluderStep.Seasons, seasons = src.getSeasonList(target).usableTitles())
            } else {
                val available = src.getEpisodeList(target).filter { !it.safeUrl().isNullOrBlank() }
                    .distinctBy { it.safeUrl() }
                    .sortedWith(compareByDescending<SEpisode> { current.episodeNumber >= 0 && it.episode_number == current.episodeNumber }
                        .thenBy { it.episode_number.takeIf { n -> n >= 0 } ?: Float.MAX_VALUE })
                copy(episodes = available, title = if (season != null) title else target)
            }
        }
        IncluderStep.Choices -> {
            val items = manualIncluderChoices(src, requireNotNull(season ?: title), requireNotNull(episode), current)
            if (items.isEmpty()) error("Источник не нашёл видео для этой серии")
            copy(choices = items)
        }
    }.copy(loading = false, error = null)
}

internal suspend fun manualIncluderChoices(
    src: AnimeCatalogueSource, title: SAnime, episode: SEpisode, current: EpisodeEntity,
): List<IncluderChoice> {
    val label = episodeNumberText(episode.episode_number)?.let { "Серия $it" } ?: episode.safeName()
    val aligned = current.episodeNumber >= 0 && current.episodeNumber == episode.episode_number
    return loadIncluderChoices(src, title.url, episode, Semaphore(5)).map {
        it.copy(manualTitle = title, manualEpisode = label, canRemember = aligned)
    }
}

/** Re-read this season's episodes; an unknown number is never a reason to reuse an old stream. */
internal suspend fun restoreManualChoices(
    src: AnimeCatalogueSource, old: IncluderChoice, current: EpisodeEntity,
): List<IncluderChoice> {
    val title = old.manualTitle ?: return emptyList()
    if (!old.canRemember || src.id != old.sourceId || old.titleUrl != title.safeUrl() || current.episodeNumber < 0) {
        return emptyList()
    }
    return matchingEpisodes(current, false, src.getEpisodeList(title))
        .filter { !it.safeUrl().isNullOrBlank() }.distinctBy { it.safeUrl() }
        .flatMap { episode ->
            // A source can offer the same number once per dub. Preserve its other releases.
            includerAttempt { manualIncluderChoices(src, title, episode, current) }.orEmpty()
        }
}
