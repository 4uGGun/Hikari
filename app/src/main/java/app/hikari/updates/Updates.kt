package app.hikari.updates

import app.hikari.catalog.Shikimori
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.UpdateRow
import app.hikari.util.episodeNumberText
import app.hikari.util.plural

/** New episodes of one favourite that came on one day. */
data class UpdateGroup(
    /** The favourite (the page to open). */
    val ownerId: Long,
    val title: String,
    val cover: String?,
    val coverSource: Long,
    /** The source the episodes came from. */
    val entrySource: Long,
    /** The episodes, in watching order. */
    val episodes: List<EpisodeEntity>,
    /** When the newest of them was found. */
    val foundAt: Long,
) {
    val unseen: List<EpisodeEntity> get() = episodes.filter { !it.seen }

    /** «Серия 12», «Серии 12–13», «Серии 1–3, 5», «7 новых серий». */
    val episodesText: String get() = episodesText(episodes)

    val key: String get() = "${ownerId}_${episodes.first().id}"
}

/** One day of «Уведомления». */
data class UpdateDay(val title: String, val groups: List<UpdateGroup>)

/**
 * The new episodes by days, the newest first; on each day the episodes of one title are one card.
 * A favourite source entry watched from a favourite Shikimori page shows up once (under the page).
 */
fun groupUpdates(rows: List<UpdateRow>, dayOf: (Long) -> String): List<UpdateDay> {
    val unique = rows
        .groupBy { it.episode.id }
        .map { (_, same) -> same.firstOrNull { it.ownerSource == Shikimori.SOURCE_ID } ?: same.first() }
    // A source entry that is a favourite itself and is also watched from a favourite page goes under the page.
    val pageOf = unique.filter { it.ownerSource == Shikimori.SOURCE_ID }.associate { it.episode.animeId to it }
    val normalized = unique.map { r ->
        val page = if (r.ownerSource != Shikimori.SOURCE_ID) pageOf[r.episode.animeId] else null
        page?.let { r.copy(ownerId = it.ownerId, ownerTitle = it.ownerTitle, ownerCover = it.ownerCover, ownerSource = it.ownerSource) } ?: r
    }
    return normalized
        .sortedByDescending { it.episode.dateFetch }
        .groupBy { dayOf(it.episode.dateFetch) }
        .map { (day, list) ->
            val groups = list.groupBy { it.ownerId }.map { (owner, items) ->
                val first = items.first()
                UpdateGroup(
                    ownerId = owner,
                    title = first.ownerTitle,
                    cover = first.ownerCover,
                    coverSource = first.ownerSource,
                    entrySource = first.entrySource,
                    episodes = items.map { it.episode }.distinctBy { it.id }.sortedWith(
                        compareBy<EpisodeEntity> { if (it.episodeNumber >= 0) it.episodeNumber else Float.MAX_VALUE }.thenBy { it.sourceOrder },
                    ),
                    foundAt = items.maxOf { it.episode.dateFetch },
                )
            }.sortedByDescending { it.foundAt }
            UpdateDay(day, groups)
        }
}

/** «Серия 12», «Серии 12–13», «Серии 1–3, 5», «7 новых серий» (also for episodes without numbers). */
fun episodesText(episodes: List<EpisodeEntity>): String {
    if (episodes.isEmpty()) return ""
    val numbers = episodes.map { it.episodeNumber }
    if (numbers.any { it < 0 }) {
        return if (episodes.size == 1) episodes[0].name.ifBlank { "Новая серия" } else plural(episodes.size, "новая серия", "новые серии", "новых серий")
    }
    val sorted = numbers.distinct().sorted()
    val parts = mutableListOf<String>()
    var start = sorted.first()
    var prev = start
    fun close() {
        val a = episodeNumberText(start) ?: start.toString()
        val b = episodeNumberText(prev) ?: prev.toString()
        parts += if (start == prev) a else "$a–$b"
    }
    for (n in sorted.drop(1)) {
        val whole = n % 1f == 0f && prev % 1f == 0f
        if (whole && n == prev + 1f) {
            prev = n
            continue
        }
        close()
        start = n
        prev = n
    }
    close()
    if (parts.size > 3) return plural(episodes.size, "новая серия", "новые серии", "новых серий")
    val word = if (sorted.size == 1) "Серия" else "Серии"
    return "$word ${parts.joinToString(", ")}"
}

/** The text of a notification line: «Фрирен — серии 12–13». */
fun notificationLine(group: UpdateGroup): String =
    "${group.title} — ${group.episodesText.replaceFirstChar { it.lowercase() }}"
