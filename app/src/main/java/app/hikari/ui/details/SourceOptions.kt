package app.hikari.ui.details

import android.graphics.drawable.Drawable
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.sortedForWatching

/**
 * A source where a catalogue title was found automatically: its own library entry and episodes.
 * The user picks sources, not search results — matching the title is Hikari's job.
 */
data class SourceOption(
    val entryId: Long,
    val sourceId: Long,
    val name: String,
    val lang: String,
    val icon: Drawable? = null,
    val iconUrl: String? = null,
    val isSora: Boolean = false,
    /** Episodes (or seasons) are being loaded. */
    val loading: Boolean = true,
    /** The source splits this title into seasons: they are shown once the source is chosen. */
    val seasons: Boolean = false,
    val error: String? = null,
    val episodes: List<EpisodeEntity> = emptyList(),
)

/** One episode of one source. */
data class EpisodeVariant(val option: SourceOption, val episode: EpisodeEntity)

/**
 * One episode number across all found sources. [episode] is what the row shows: the episode of
 * the preferred source with the watch state of all sources (seen anywhere — seen here).
 */
data class MergedEpisode(
    val number: Float,
    val episode: EpisodeEntity,
    val variants: List<EpisodeVariant>,
) {
    val key: String get() = "m_$number"
}

/** Progress of the automatic search for a catalogue title. */
data class SourceSearch(
    val started: Boolean = false,
    val running: Boolean = false,
    val hasSources: Boolean = true,
    val done: Int = 0,
    val total: Int = 0,
    val found: Int = 0,
)

/**
 * Episodes of several sources as one list: as long as the longest one, every number once.
 * Sources are tried in order: [preferredEntryId] first, then the ones with more episodes.
 * Episodes without a number get their position in the watching order.
 */
internal fun mergeEpisodes(options: List<SourceOption>, preferredEntryId: Long?): List<MergedEpisode> {
    val usable = options
        .filter { !it.seasons && it.episodes.isNotEmpty() }
        .sortedWith(compareByDescending<SourceOption> { it.entryId == preferredEntryId }.thenByDescending { it.episodes.size })
    if (usable.isEmpty()) return emptyList()
    val groups = HashMap<Float, MutableList<EpisodeVariant>>()
    usable.forEach { option ->
        option.episodes.sortedForWatching().forEachIndexed { index, ep ->
            val number = if (ep.episodeNumber >= 0) ep.episodeNumber else (index + 1).toFloat()
            val list = groups.getOrPut(number) { mutableListOf() }
            if (list.none { it.option.entryId == option.entryId }) list += EpisodeVariant(option, ep)
        }
    }
    return groups.entries.sortedBy { it.key }.map { (number, variants) ->
        val first = variants.first().episode
        val watched = variants.maxBy { it.episode.lastWatchedAt }.episode
        val progressFrom = if (watched.lastWatchedAt > 0) watched else first
        MergedEpisode(
            number = number,
            episode = first.copy(
                episodeNumber = number,
                seen = variants.any { it.episode.seen },
                lastPositionMs = progressFrom.lastPositionMs,
                durationMs = progressFrom.durationMs,
                lastWatchedAt = watched.lastWatchedAt,
                scanlator = null,
            ),
            variants = variants,
        )
    }
}
