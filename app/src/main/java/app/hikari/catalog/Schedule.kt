package app.hikari.catalog

import app.hikari.util.RU
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

/** Days and times of new episodes in words: «сегодня в 18:00», «в четверг», «Пятница, 13 ноября». */
object Schedule {
    /** How long an episode counts as «just out» after its date: Shikimori moves to the next one with a delay. */
    const val AIRED_GRACE_MS = 6 * 3_600_000L

    const val DAY_MS = 24 * 3_600_000L

    /** Shikimori's «2026-11-13T18:00:00+03:00» in milliseconds; null when it is not a date. */
    fun parseTime(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
    }

    /** The number of the next episode: one after the aired ones. */
    fun nextEpisode(anime: CatalogAnime): Int {
        val next = anime.episodesAired + 1
        return if (anime.episodes > 0) next.coerceAtMost(anime.episodes) else next
    }

    /** «Сегодня», «Завтра», «Вчера», «Пятница, 13 ноября». */
    fun dayTitle(day: Long, now: Long): String = when (daysBetween(now, day)) {
        0 -> "Сегодня"
        1 -> "Завтра"
        -1 -> "Вчера"
        else -> SimpleDateFormat("EEEE, d MMMM", RU).format(Date(day)).replaceFirstChar { it.titlecase(RU) }
    }

    /** «сегодня», «завтра», «вчера», «в четверг» (within a week either way), «13 ноября». */
    fun dayText(at: Long, now: Long): String = when (daysBetween(now, at)) {
        0 -> "сегодня"
        1 -> "завтра"
        -1 -> "вчера"
        in 2..6, in -6..-2 -> weekdayIn(at)
        else -> SimpleDateFormat("d MMMM", RU).format(Date(at))
    }

    /** «сегодня в 18:00», «завтра в 18:00», «в четверг в 18:00», «13 ноября в 18:00». */
    fun whenText(at: Long, now: Long): String = dayText(at, now) + " в " + SimpleDateFormat("HH:mm", RU).format(Date(at))

    /** «Серия 8 выйдет в четверг в 18:00» from Shikimori's date; null when it has none. */
    fun nextEpisodeText(anime: CatalogAnime, now: Long = System.currentTimeMillis()): String? {
        val at = parseTime(anime.nextEpisodeAt) ?: return null
        if (at < now - AIRED_GRACE_MS) return null
        val verb = if (at <= now) "вышла" else "выйдет"
        return "Серия ${nextEpisode(anime)} $verb ${whenText(at, now)}"
    }

    /** «в понедельник», «во вторник», «в среду»… */
    fun weekdayIn(at: Long): String = when (Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> "в понедельник"
        Calendar.TUESDAY -> "во вторник"
        Calendar.WEDNESDAY -> "в среду"
        Calendar.THURSDAY -> "в четверг"
        Calendar.FRIDAY -> "в пятницу"
        Calendar.SATURDAY -> "в субботу"
        else -> "в воскресенье"
    }

    /** «по вторникам», «по четвергам»… */
    fun weekdayEvery(at: Long): String = when (Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> "по понедельникам"
        Calendar.TUESDAY -> "по вторникам"
        Calendar.WEDNESDAY -> "по средам"
        Calendar.THURSDAY -> "по четвергам"
        Calendar.FRIDAY -> "по пятницам"
        Calendar.SATURDAY -> "по субботам"
        else -> "по воскресеньям"
    }

    /** Calendar days from [from] to [to] on the device: 0 — the same day, 1 — the next one, -1 — the day before. */
    fun daysBetween(from: Long, to: Long): Int {
        val a = startOfDay(from)
        val b = startOfDay(to)
        // Days are 23 or 25 hours long when the clocks change: rounding takes care of it.
        return Math.round((b - a) / DAY_MS.toDouble()).toInt()
    }

    fun startOfDay(at: Long): Long = Calendar.getInstance().apply {
        timeInMillis = at
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** The day [days] days after the day of [at], at its start. */
    fun addDays(at: Long, days: Int): Long = Calendar.getInstance().apply {
        timeInMillis = startOfDay(at)
        add(Calendar.DAY_OF_YEAR, days)
    }.timeInMillis
}
