package app.hikari.data

import app.hikari.catalog.Schedule
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.ReleaseRow
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlin.math.floor

/** How a source puts the episodes of a title out, learnt from the dates of the episodes it has. */
data class ReleasePattern(
    /** The last time the source put episodes out. */
    val lastAt: Long,
    /** Days between the drops: 7 — weekly. */
    val intervalDays: Int,
    /** The source gives times of day, not only dates (or Hikari's own check times): the forecast has a time. */
    val timeKnown: Boolean,
    /** The number of the next episode, when the episodes are numbered. */
    val nextNumber: Int?,
)

/** The next episode of a title in its source: when it is expected and whether it is late. */
data class Forecast(val at: Long, val pattern: ReleasePattern, val overdue: Boolean) {
    val episode: Int? get() = pattern.nextNumber
}

/**
 * The release calendar of the sources: when the episodes came out in the source a title is watched from and when the
 * next one comes, by the rhythm of the last ones. Not the Japanese airing dates — dubs and subtitles come later, and
 * each source has its own day.
 */
object ReleaseForecast {
    /** Episodes put out within this time of each other are one drop (a batch, the first upload of a title). */
    const val BATCH_MS = 12 * 3_600_000L

    /** A rhythm slower than this is no rhythm. */
    const val MAX_INTERVAL_DAYS = 16

    /** Drops looked at: the rhythm of a title changes over the seasons. */
    const val RECENT_DROPS = 7

    /** A forecast late by more than this many intervals is dropped: the source stopped or finished. */
    const val STALE_INTERVALS = 2

    /** When the source put the episode out: its own date, else when Hikari found it; 0 — unknown. */
    fun releaseTime(ep: EpisodeEntity): Long = when {
        ep.dateUpload > 0 -> ep.dateUpload
        ep.dateFetch > 0 -> ep.dateFetch
        else -> 0
    }

    /** The rhythm of [episodes] (one source entry); null when there are too few dates or no rhythm in them. */
    fun pattern(episodes: List<EpisodeEntity>, now: Long = System.currentTimeMillis()): ReleasePattern? {
        val dated = episodes
            .map { it to releaseTime(it) }
            .filter { (_, t) -> t > 0 && t <= now + Schedule.DAY_MS }
            .sortedBy { it.second }
        if (dated.size < 2) return null
        val drops = mutableListOf<Long>()
        dated.forEach { (_, t) -> if (drops.isEmpty() || t - drops.last() > BATCH_MS) drops += t }
        val recent = drops.takeLast(RECENT_DROPS)
        val gaps = recent.zipWithNext { a, b -> b - a }
        if (gaps.isEmpty()) return null
        val median = gaps.sorted()[gaps.size / 2]
        val days = Math.round(median / Schedule.DAY_MS.toDouble()).toInt()
        if (days !in 1..MAX_INTERVAL_DAYS) return null
        // A single gap is trusted only when it looks weekly.
        if (gaps.size < 2 && days !in 6..8) return null
        val last = recent.last()
        val lastDrop = dated.filter { (_, t) -> t >= last }.map { it.first }
        // Times from the source itself and not just dates (midnight UTC): the time of day can be told.
        val timeKnown = lastDrop.all { it.dateUpload > 0 } && lastDrop.any { it.dateUpload % Schedule.DAY_MS != 0L }
        val maxNumber = episodes.maxOfOrNull { it.episodeNumber }?.takeIf { it >= 0 }
        return ReleasePattern(
            lastAt = last,
            intervalDays = days,
            timeKnown = timeKnown,
            nextNumber = maxNumber?.let { floor(it).toInt() + 1 },
        )
    }

    /**
     * The next episode of [episodes]: a rhythm, a day after the last drop. Null when there is none, when the source
     * says the title is finished ([status]) or when it is late by more than [STALE_INTERVALS] intervals.
     */
    fun forecast(episodes: List<EpisodeEntity>, status: Int, now: Long = System.currentTimeMillis()): Forecast? {
        if (status == SAnime.COMPLETED || status == SAnime.CANCELLED || status == SAnime.PUBLISHING_FINISHED) return null
        val pattern = pattern(episodes, now) ?: return null
        val at = expectedAt(pattern.lastAt, pattern.intervalDays, pattern.timeKnown)
        if (now - at > STALE_INTERVALS * pattern.intervalDays * Schedule.DAY_MS) return null
        val overdue = Schedule.startOfDay(at) < Schedule.startOfDay(now)
        return Forecast(at, pattern, overdue)
    }

    /** The day [days] after [last]: at its time of day when it is known, else at the start of the day. */
    private fun expectedAt(last: Long, days: Int, timeKnown: Boolean): Long {
        val day = Schedule.addDays(last, days)
        return if (timeKnown) day + (last - Schedule.startOfDay(last)) else day
    }

    /** «Серия 8 ожидается в четверг в 20:15», «Серия 8 ожидается завтра», «Серия 8 задерживается». */
    fun text(f: Forecast, now: Long = System.currentTimeMillis()): String {
        val what = f.episode?.let { "Серия $it" } ?: "Новая серия"
        return when {
            f.overdue -> "$what задерживается"
            f.pattern.timeKnown -> "$what ожидается " + Schedule.whenText(f.at, now)
            else -> "$what ожидается " + Schedule.dayText(f.at, now)
        }
    }

    /** «по вторникам», «каждый день», «раз в 3 дня». */
    fun rhythmText(p: ReleasePattern): String = when (p.intervalDays) {
        7 -> Schedule.weekdayEvery(p.lastAt)
        1 -> "каждый день"
        else -> "раз в " + app.hikari.util.plural(p.intervalDays, "день", "дня", "дней")
    }

    /** The calendar of the favourites from [rows] for the days around [now]. */
    fun calendar(rows: List<ReleaseRow>, now: Long = System.currentTimeMillis(), back: Int = 7, ahead: Int = 7): ReleaseCalendar {
        val today = Schedule.startOfDay(now)
        val first = Schedule.addDays(today, -back)
        val end = Schedule.addDays(today, ahead + 1)
        val byDay = HashMap<Long, MutableList<CalendarItem>>()
        var unknown = 0
        rows.groupBy { it.ownerId }.forEach { (_, list) ->
            val head = list.first()
            val title = CalendarTitle(head.ownerId, head.ownerTitle, head.ownerCover, head.ownerSource, head.entrySource)
            // A title watched through several entries: the one that put something out last.
            val entry = list.groupBy { it.episode.animeId }.values.maxBy { l -> l.maxOf { releaseTime(it.episode) } }
            val episodes = entry.map { it.episode }
            // What came out on the days shown.
            episodes.filter { releaseTime(it) in first until end && releaseTime(it) <= now }
                .groupBy { Schedule.startOfDay(releaseTime(it)) }
                .forEach { (day, eps) ->
                    val sorted = eps.sortedBy { it.episodeNumber }
                    byDay.getOrPut(day) { mutableListOf() } += CalendarItem(title, eps.maxOf(::releaseTime), released = sorted, timeKnown = sorted.all { it.dateUpload > 0 && it.dateUpload % Schedule.DAY_MS != 0L })
                }
            val forecast = forecast(episodes, entry.first().entryStatus, now)
            if (forecast == null) {
                val recent = episodes.any { releaseTime(it) > now - 30 * Schedule.DAY_MS }
                if (recent && entry.first().entryStatus != SAnime.COMPLETED) unknown++
                return@forEach
            }
            if (forecast.overdue) {
                byDay.getOrPut(today) { mutableListOf() } += CalendarItem(title, forecast.at, forecast = forecast)
                return@forEach
            }
            // The next drops within the days shown, a number for each.
            var at = forecast.at
            var number = forecast.episode
            while (at < end) {
                if (at >= first) {
                    val f = forecast.copy(at = at, pattern = forecast.pattern.copy(nextNumber = number))
                    byDay.getOrPut(Schedule.startOfDay(at)) { mutableListOf() } += CalendarItem(title, at, forecast = f)
                }
                at = Schedule.addDays(at, forecast.pattern.intervalDays) + (at - Schedule.startOfDay(at))
                number = number?.plus(1)
            }
        }
        val days = (0..back + ahead).map { i ->
            val day = Schedule.addDays(first, i)
            val items = byDay[day].orEmpty().sortedWith(
                compareBy<CalendarItem> { it.forecast?.overdue != true }.thenBy { it.at }.thenBy { it.title.title },
            )
            CalendarDay(day, items)
        }
        return ReleaseCalendar(days, unknown)
    }
}

/** A favourite of the calendar: the page to open and the source it is watched from. */
data class CalendarTitle(val ownerId: Long, val title: String, val cover: String?, val coverSource: Long, val entrySource: Long)

/** A title on a day of the calendar: episodes that came out ([released]) or the one expected ([forecast]). */
data class CalendarItem(
    val title: CalendarTitle,
    val at: Long,
    val released: List<EpisodeEntity> = emptyList(),
    val forecast: Forecast? = null,
    val timeKnown: Boolean = forecast?.pattern?.timeKnown == true,
) {
    val key: String get() = "${title.ownerId}_${if (forecast != null) "f" else "r"}_$at"
}

data class CalendarDay(val day: Long, val items: List<CalendarItem>)

/** The days of the calendar; [unknown] — titles that come out but have no rhythm yet. */
data class ReleaseCalendar(val days: List<CalendarDay>, val unknown: Int)
