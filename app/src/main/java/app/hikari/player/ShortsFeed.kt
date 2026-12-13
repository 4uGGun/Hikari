package app.hikari.player

import app.hikari.AppContainer
import app.hikari.catalog.Shikimori
import app.hikari.data.db.AnimeEntity
import app.hikari.source.SourceManager
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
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

object ShortsFeed {
    const val QUEUE_SIZE = 5
    /**
     * Builds a randomized pool with at most one episode per anime. Pinned sources appear first in their saved order,
     * followed by other installed video sources. The screen can take [QUEUE_SIZE] items and keep filling ahead.
     */
    suspend fun candidates(container: AppContainer): List<ShortsEpisode> {
        container.sources.awaitReady()
        val sourceEntries = container.sources.entries.value
        val pinnedSourceIds = container.settings.current.pinnedIds
        val allAnime = container.library.animeDao.all()
        val allAnimeById = allAnime.associateBy { it.id }
        val animeById = allAnime
            .asSequence()
            .filter { anime ->
                anime.source != Shikimori.SOURCE_ID &&
                    anime.fetchType == AnimeEntity.FETCH_EPISODES &&
                    !isTorrentReference(anime.url)
            }
            .filter { anime ->
                val entry = sourceEntries[anime.source] ?: return@filter false
                !isTorrentSource(entry)
            }
            .associateBy { it.id }
        if (animeById.isEmpty()) return emptyList()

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

        return orderCandidates(episodeCandidates, pinnedSourceIds)
            .map {
                ShortsEpisode(
                    animeId = it.animeId,
                    episodeId = it.episodeId,
                    sourceId = it.sourceId,
                    animeTitle = it.animeTitle,
                    episodeTitle = it.episodeTitle,
                    coverUrl = it.coverUrl,
                    libraryAnimeId = it.libraryAnimeId,
                    catalogMalId = it.catalogMalId,
                    inLibrary = it.inLibrary,
                )
            }
    }

    /** Pinned source order wins, then each title and episode are sampled without replacement. */
    internal fun orderCandidates(
        candidates: List<ShortsCandidate>,
        pinnedSourceIds: List<Long>,
        random: Random = Random.Default,
    ): List<ShortsCandidate> {
        val pinnedRank = pinnedSourceIds.withIndex().associate { (index, sourceId) -> sourceId to index }
        return candidates
            .shuffled(random)
            .sortedBy { pinnedRank[it.sourceId] ?: pinnedSourceIds.size }
            .distinctBy { it.titleId }
    }

    /** Starts a fresh shuffled pass and avoids repeating the last title at the cycle boundary when possible. */
    internal fun nextCycle(
        pool: List<ShortsEpisode>,
        previousTitleId: Long?,
        random: Random = Random.Default,
    ): List<ShortsEpisode> {
        val cycle = pool.shuffled(random)
        if (cycle.size < 2 || previousTitleId == null || cycle.first().libraryAnimeId != previousTitleId) return cycle
        val different = cycle.indexOfFirst { it.libraryAnimeId != previousTitleId }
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
