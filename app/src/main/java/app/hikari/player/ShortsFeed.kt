package app.hikari.player

import app.hikari.AppContainer
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.Shikimori
import app.hikari.data.ShortsTitleMode
import app.hikari.data.db.AnimeEntity
import app.hikari.source.SourceManager
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
import app.hikari.ui.browse.languageEnabled
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import kotlin.random.Random

/** One episode from one title, available for the Shorts queue. */
data class ShortsEpisode(
    val animeId: Long,
    val episodeId: Long,
    val sourceId: Long? = null,
    val animeTitle: String = "",
    val episodeTitle: String = "",
    val coverUrl: String? = null,
    val libraryAnimeId: Long = animeId,
    val catalogMalId: Long? = null,
    val mediaKind: String? = null,
    val inLibrary: Boolean = false,
)

/** A locally available episode before it is reduced to one episode per anime. */
internal data class ShortsCandidate(
    val sourceId: Long,
    val animeId: Long,
    val episodeId: Long,
    /** Same Shikimori title across multiple source entries, or the local anime ID when unlinked. */
    val titleId: Long,
    val animeTitle: String = "",
    val episodeTitle: String = "",
    val coverUrl: String? = null,
    val libraryAnimeId: Long = titleId,
    val catalogMalId: Long? = null,
    val inLibrary: Boolean = false,
)

internal data class ShortsFeedBatch(val episodes: List<ShortsEpisode>, val fallbackNotice: String? = null)

object ShortsFeed {
    const val QUEUE_SIZE = 5
    /** Compatibility entry point for the standalone Shorts player. */
    suspend fun candidates(container: AppContainer): List<ShortsEpisode> {
        val settings = container.settings.current
        return load(container, mode = settings.shortsTitleMode, filter = settings.shortsFilter).episodes
    }

    internal suspend fun load(
        container: AppContainer,
        mode: ShortsTitleMode = container.settings.current.shortsTitleMode,
        excludedMalIds: Set<Long> = emptySet(),
        onlyNew: Boolean = false,
        random: Random = Random.Default,
        filter: CatalogFilter = container.settings.current.shortsFilter,
    ): ShortsFeedBatch {
        container.sources.awaitReady()
        val settings = container.settings.current
        val sourceEntries = container.sources.entries.value.filter { (id, entry) ->
            id != Shikimori.SOURCE_ID && id.toString() !in settings.hiddenSources &&
                !isTorrentSource(entry) && (settings.showNsfw || entry.extension?.isNsfw != true) &&
                (id in settings.pinnedIds || languageEnabled(entry.source.lang, settings.languages))
        }
        val pinnedSourceIds = settings.pinnedIds.takeIf { settings.preferPinnedSource }.orEmpty()
        if (sourceEntries.isEmpty()) return ShortsFeedBatch(emptyList(), "Нет включённых источников с видео.")

        val discovery = findShortsInCatalog(
            container, mode, sourceEntries.values.mapNotNull { it.source as? AnimeCatalogueSource },
            pinnedSourceIds, !settings.showNsfw, excludedMalIds, random, filter = filter,
        )
        if (discovery.candidates.isNotEmpty()) return ShortsFeedBatch(
            orderCandidates(discovery.candidates, pinnedSourceIds, random).map(ShortsCandidate::toEpisode),
        )
        if (onlyNew) return ShortsFeedBatch(emptyList())
        explicitShortsFilterNotice(filter, discovery.catalogAnswered)?.let { notice ->
            return ShortsFeedBatch(emptyList(), notice)
        }

        // Only the default feed may recover from cache, which has no exact catalogue-filter evidence.
        val allAnime = container.library.animeDao.all()
        val allAnimeById = allAnime.associateBy { it.id }
        val animeById = allAnime
            .asSequence()
            .filter { anime ->
                anime.source != Shikimori.SOURCE_ID &&
                    anime.fetchType == AnimeEntity.FETCH_EPISODES &&
                    !isTorrentReference(anime.url)
            }
            .filter { it.source in sourceEntries }
            .associateBy { it.id }
        val reason = if (discovery.catalogAnswered) "В выбранной подборке нет доступных серий."
            else "Не удалось получить подборку из каталога."
        if (animeById.isEmpty()) return ShortsFeedBatch(emptyList(), reason)

        val episodeCandidates = container.library.episodeDao.all()
            .asSequence()
            .filter { episode ->
                val anime = animeById[episode.animeId] ?: return@filter false
                episode.url.isNotBlank() && !isTorrentReference(episode.url) &&
                    !isTorrentReference(anime.url)
            }
            .map { episode ->
                val anime = animeById.getValue(episode.animeId)
                ShortsCandidate(
                    sourceId = anime.source,
                    animeId = anime.id,
                    episodeId = episode.id,
                    titleId = anime.catalogId ?: anime.id,
                    animeTitle = anime.title,
                    episodeTitle = episode.name,
                    coverUrl = (allAnimeById[anime.catalogId ?: anime.id]?.thumbnailUrl ?: anime.thumbnailUrl),
                    libraryAnimeId = anime.catalogId ?: anime.id,
                    catalogMalId = anime.catalogId?.let(allAnimeById::get)?.url?.let(Shikimori::idFromUrl),
                    inLibrary = allAnimeById[anime.catalogId ?: anime.id]?.favorite ?: anime.favorite,
                )
            }
            .toList()

        val cached = orderCandidates(episodeCandidates, pinnedSourceIds, random).map(ShortsCandidate::toEpisode)
        return ShortsFeedBatch(cached, if (cached.isEmpty()) reason else "$reason Показываем сохранённые тайтлы без фильтра.")
    }

    /** Sample titles first; pins only choose among copies of the same title. */
    internal fun orderCandidates(
        candidates: List<ShortsCandidate>,
        pinnedSourceIds: List<Long>,
        random: Random = Random.Default,
    ): List<ShortsCandidate> {
        val pinnedRank = pinnedSourceIds.withIndex().associate { (index, sourceId) -> sourceId to index }
        return candidates.groupBy { it.catalogMalId?.let { id -> "mal:$id" } ?: "local:${it.titleId}" }
            .values.shuffled(random).map { title ->
                val bySource = title.groupBy { it.sourceId }
                val pinned = bySource.keys.filter { it in pinnedRank }.minByOrNull { pinnedRank.getValue(it) }
                val source = pinned ?: bySource.keys.toList().random(random)
                bySource.getValue(source).distinctBy { it.episodeId }.random(random)
            }
    }

    /** Starts a fresh shuffled pass and avoids repeating the last title at the cycle boundary when possible. */
    internal fun nextCycle(
        pool: List<ShortsEpisode>,
        previousTitleId: Long?,
        random: Random = Random.Default,
        previousCatalogId: Long? = null,
    ): List<ShortsEpisode> {
        fun matchesPrevious(episode: ShortsEpisode) = if (previousCatalogId != null && episode.catalogMalId != null)
            previousCatalogId == episode.catalogMalId else previousTitleId == episode.libraryAnimeId
        val cycle = pool.distinctBy(ShortsEpisode::feedTitleKey).shuffled(random)
        if (cycle.size < 2 || !matchesPrevious(cycle.first())) return cycle
        val different = cycle.indexOfFirst { !matchesPrevious(it) }
        if (different < 0) return cycle
        return cycle.toMutableList().apply {
            add(0, removeAt(different))
        }
    }

    /** Hikari torrent packages and tracker extensions are never candidates. */
    internal fun isTorrentSource(entry: SourceManager.Entry): Boolean {
        if (entry.hikari?.torrents == true || (entry.source as? HikariSource)?.usesTorrents == true) return true
        if (entry.source.javaClass.name.contains(".torrent.", ignoreCase = true)) return true
        return listOfNotNull(entry.extension?.pkgName, entry.extension?.name, entry.source.name)
            .any { value -> value.contains("torrent", ignoreCase = true) || value.contains("торрент", ignoreCase = true) }
    }

    /** Magnet, .torrent, Hikari package torrent, or TorrServer stream link. */
    internal fun isTorrentReference(url: String): Boolean {
        val value = url.trim()
        if (value.isEmpty()) return false
        if (TorrServerClient.isTorrent(value) || HikariSource.isPackageTorrent(value)) return true
        return TorrServerClient.streamTarget(value) != null
    }
}

/** Explicit filters must not be bypassed with unrelated saved titles after a failed/empty lookup. */
internal fun explicitShortsFilterNotice(filter: CatalogFilter, catalogAnswered: Boolean): String? =
    if (filter.activeCount == 0) null
    else if (catalogAnswered) "По выбранным фильтрам нет доступных видео."
    else "Не удалось получить видео по выбранным фильтрам. Попробуйте ещё раз."

internal fun ShortsEpisode.feedTitleKey() = catalogMalId?.let { "mal:$it" } ?: "local:$libraryAnimeId"

private fun ShortsCandidate.toEpisode() = ShortsEpisode(
    animeId = animeId, episodeId = episodeId, sourceId = sourceId, animeTitle = animeTitle,
    episodeTitle = episodeTitle, coverUrl = coverUrl, libraryAnimeId = libraryAnimeId,
    catalogMalId = catalogMalId, inLibrary = inLibrary,
)
