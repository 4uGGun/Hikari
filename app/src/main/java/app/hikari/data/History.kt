package app.hikari.data

import app.hikari.data.db.EntryStats
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.HistoryRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** One title of the history: all its watched episodes, from every source it was watched in. */
data class HistoryTitle(
    /** The page to open (the Shikimori entry when the title is known there). */
    val ownerId: Long,
    val title: String,
    val cover: String?,
    /** Source of the cover, for loading it. */
    val coverSource: Long,
    /** The episode watched last, and the source it was watched in. */
    val last: EpisodeEntity,
    val lastSource: Long,
    val watchedAt: Long,
    /** Watched episodes and how many the title has (in the most complete source). */
    val seen: Int,
    val total: Int,
    /** The sources it was watched in, the latest first. */
    val sources: List<Long>,
    /** Source entries with history, for removing the title from it. */
    val entryIds: List<Long>,
    /** The page ([ownerId]) is in the favourites. */
    val favorite: Boolean = false,
) {
    val seenProgress: Float get() = if (total > 0) (seen.toFloat() / total).coerceIn(0f, 1f) else 0f

    /** The last episode was not watched to the end: «▶» continues it. */
    fun isUnfinished(markPercent: Float): Boolean = !last.isFinished(markPercent)
}

/** Watched to the end: marked seen, or played past the «просмотрено» mark. */
fun EpisodeEntity.isFinished(markPercent: Float): Boolean = seen || (durationMs > 0 && progress >= markPercent)

/**
 * Turns the watched episodes (newest first) into titles: episodes of the same Shikimori entry are one
 * title even when they come from different sources. Watched episodes are counted by their numbers, so the
 * same episode watched in two sources counts once.
 */
fun groupHistory(rows: List<HistoryRow>, stats: List<EntryStats>): List<HistoryTitle> {
    val byEntry = stats.associateBy { it.animeId }
    return rows.groupBy { it.ownerId }.map { (owner, list) ->
        val latest = list.maxBy { it.episode.lastWatchedAt }
        val entries = list.sortedByDescending { it.episode.lastWatchedAt }.map { it.episode.animeId }.distinct()
        val entryStats = entries.mapNotNull { byEntry[it] }
        val numbers = entryStats.flatMapTo(HashSet()) { s ->
            s.seenNumbers?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }.orEmpty()
        }
        val seen = maxOf(numbers.size, entryStats.maxOfOrNull { it.seen } ?: 0)
        val total = maxOf(entryStats.maxOfOrNull { it.total } ?: 0, seen)
        HistoryTitle(
            ownerId = owner,
            title = latest.ownerTitle,
            cover = latest.ownerCover,
            coverSource = latest.ownerSource,
            last = latest.episode,
            lastSource = latest.entrySource,
            watchedAt = latest.episode.lastWatchedAt,
            seen = seen,
            total = total,
            sources = list.sortedByDescending { it.episode.lastWatchedAt }.map { it.entrySource }.distinct(),
            entryIds = entries,
            favorite = list.any { it.ownerFavorite },
        )
    }.sortedByDescending { it.watchedAt }
}

/** The history by titles, the latest first. */
fun LibraryRepository.observeHistoryTitles(limit: Int = 1000): Flow<List<HistoryTitle>> =
    combine(episodeDao.observeHistoryRows(limit), episodeDao.observeHistoryStats()) { rows, stats -> groupHistory(rows, stats) }

/**
 * What «Продолжить» plays for a title: the last episode if it is not finished, else the next unwatched one
 * of the same source. Null when everything after it is watched.
 */
suspend fun LibraryRepository.continueTarget(title: HistoryTitle, markPercent: Float): EpisodeEntity? {
    val ep = title.last
    if (!ep.isFinished(markPercent)) return ep
    val list = episodeDao.forAnime(ep.animeId).sortedForWatching()
    val idx = list.indexOfFirst { it.id == ep.id }
    return list.drop(idx + 1).firstOrNull { !it.seen }
}
