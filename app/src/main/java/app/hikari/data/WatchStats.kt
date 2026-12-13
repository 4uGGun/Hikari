package app.hikari.data

import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.genreList
import java.util.Calendar
import java.util.TimeZone

/** Episodes finished in one month; [month] is 0–11 as in [Calendar]. */
data class MonthCount(val year: Int, val month: Int, val episodes: Int)

data class WatchStats(
    /** Different episodes watched to the end (one episode in two sources is one). */
    val episodes: Int = 0,
    /** Time in the player: whole episodes for watched ones, the position for the rest. */
    val watchMs: Long = 0,
    /** Titles with at least one watched episode. */
    val titles: Int = 0,
    val finishedTitles: Int = 0,
    val library: Int = 0,
    /** Days with watching among the last 30. */
    val activeDays30: Int = 0,
    /** Days in a row with watching up to today (or yesterday — today isn't over yet). */
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val months: List<MonthCount> = emptyList(),
    /** Genre → titles; the five most watched. */
    val genres: List<Pair<String, Int>> = emptyList(),
    /** Title → episodes; the five with the most watched episodes. */
    val topTitles: List<Pair<String, Int>> = emptyList(),
) {
    val isEmpty: Boolean get() = episodes == 0 && watchMs == 0L
}

private const val DAY_MS = 24L * 60 * 60 * 1000

private fun dayOf(time: Long, zone: TimeZone): Long = Math.floorDiv(time + zone.getOffset(time), DAY_MS)

/**
 * Statistics from the episodes with progress and the titles of the database. A source entry linked to a catalogue
 * entry counts as that title, so one title watched in two sources is one title.
 */
fun computeWatchStats(
    episodes: List<EpisodeEntity>,
    anime: List<AnimeEntity>,
    now: Long,
    zone: TimeZone = TimeZone.getDefault(),
    monthsBack: Int = 6,
): WatchStats {
    val byId = anime.associateBy { it.id }
    val catalogOf = HashMap<Long, Long>()
    for (a in anime) a.linkedAnimeId?.let { catalogOf.putIfAbsent(it, a.id) }
    fun owner(entryId: Long): Long = byId[entryId]?.catalogId ?: catalogOf[entryId] ?: entryId

    val seen = HashMap<Long, HashSet<String>>()
    val days = HashSet<Long>()
    val perMonth = HashMap<Int, Int>()
    val cal = Calendar.getInstance(zone)
    var watchMs = 0L
    for (ep in episodes) {
        if (ep.seen) {
            val key = if (ep.episodeNumber >= 0f) "n" + ep.episodeNumber else "id" + ep.id
            val added = seen.getOrPut(owner(ep.animeId)) { HashSet() }.add(key)
            if (added && ep.lastWatchedAt > 0) {
                cal.timeInMillis = ep.lastWatchedAt
                val m = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
                perMonth[m] = (perMonth[m] ?: 0) + 1
            }
        }
        if (ep.lastWatchedAt > 0) {
            watchMs += when {
                ep.seen && ep.durationMs > 0 -> ep.durationMs
                ep.durationMs > 0 -> ep.lastPositionMs.coerceIn(0, ep.durationMs)
                else -> ep.lastPositionMs.coerceAtLeast(0)
            }
            days += dayOf(ep.lastWatchedAt, zone)
        }
    }

    val today = dayOf(now, zone)
    var streak = 0
    var d = if (today in days) today else today - 1
    while (d in days) {
        streak++
        d--
    }
    var best = 0
    var run = 0
    var previous = Long.MIN_VALUE
    for (day in days.sorted()) {
        run = if (previous != Long.MIN_VALUE && day == previous + 1) run + 1 else 1
        if (run > best) best = run
        previous = day
    }

    cal.timeInMillis = now
    val current = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
    val months = (monthsBack - 1 downTo 0).map { back ->
        val m = current - back
        MonthCount(m / 12, m % 12, perMonth[m] ?: 0)
    }

    val genreCount = HashMap<String, Int>()
    val genreName = HashMap<String, String>()
    for ((owner, keys) in seen) {
        if (keys.isEmpty()) continue
        val a = byId[owner] ?: continue
        for (g in a.genreList()) {
            val k = g.lowercase()
            genreName.putIfAbsent(k, g)
            genreCount[k] = (genreCount[k] ?: 0) + 1
        }
    }
    val genres = genreCount.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(5)
        .map { (genreName[it.key] ?: it.key) to it.value }
    val top = seen.entries
        .filter { it.value.isNotEmpty() }
        .sortedByDescending { it.value.size }
        .mapNotNull { e -> byId[e.key]?.title?.let { it to e.value.size } }
        .take(5)

    return WatchStats(
        episodes = seen.values.sumOf { it.size },
        watchMs = watchMs,
        titles = seen.count { it.value.isNotEmpty() },
        activeDays30 = days.count { it in (today - 29)..today },
        streak = streak,
        bestStreak = best,
        months = months,
        genres = genres,
        topTitles = top,
    )
}

/** «3 д 4 ч», «12 ч 30 мин», «45 мин». */
fun watchTimeText(ms: Long): String {
    val minutes = ms / 60_000
    val hours = minutes / 60
    val days = hours / 24
    return when {
        days >= 1 -> "$days д ${hours % 24} ч"
        hours >= 1 -> "$hours ч ${minutes % 60} мин"
        else -> "$minutes мин"
    }
}
