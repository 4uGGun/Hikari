package app.hikari.ui.history

import app.hikari.data.HistorySort
import app.hikari.data.HistoryTitle
import app.hikari.data.isFinished
import app.hikari.ui.favorites.searchKey
import java.text.Collator
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** How far the title is watched. */
enum class HistoryProgress(val title: String) {
    ALL("Любой"),
    LEFT("Не досмотрен"),
    PAUSED("Серия на паузе"),
    DONE("Досмотрен"),
}

/** Whether the title is in the library. */
enum class HistoryLibrary(val title: String) {
    ALL("Неважно"),
    IN_LIBRARY("В библиотеке"),
    NOT_IN_LIBRARY("Не в библиотеке"),
}

/** When the title was watched last. */
enum class HistoryPeriod(val title: String) {
    ALL("Всё время"),
    TODAY("Сегодня"),
    WEEK("За неделю"),
    MONTH("За месяц"),
    ;

    /** The earliest moment that still counts; null — any. */
    fun since(now: Long, zone: ZoneId): Long? = when (this) {
        ALL -> null
        TODAY -> Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        WEEK -> now - 7 * DAY_MS
        MONTH -> now - 30 * DAY_MS
    }
}

private const val DAY_MS = 24L * 60 * 60 * 1000

/** Nothing of the episode or the title is left to watch. */
fun HistoryTitle.isDone(markPercent: Float): Boolean = total > 0 && seen >= total && last.isFinished(markPercent)

fun HistoryTitle.matches(progress: HistoryProgress, markPercent: Float): Boolean = when (progress) {
    HistoryProgress.ALL -> true
    HistoryProgress.LEFT -> !isDone(markPercent)
    HistoryProgress.PAUSED -> isUnfinished(markPercent)
    HistoryProgress.DONE -> isDone(markPercent)
}

fun HistoryTitle.matches(library: HistoryLibrary): Boolean = when (library) {
    HistoryLibrary.ALL -> true
    HistoryLibrary.IN_LIBRARY -> favorite
    HistoryLibrary.NOT_IN_LIBRARY -> !favorite
}

/** Every word of the query is in the title, with or without its spaces («ванпис» finds «Ван Пис»). */
internal fun titleMatches(title: String, words: List<String>): Boolean {
    val name = searchKey(title)
    val joined = name.replace(" ", "")
    return words.all { it in name || it in joined }
}

/** The history as the screen shows it: searched by name, filtered and sorted. */
fun List<HistoryTitle>.historyShown(
    query: String,
    progress: HistoryProgress,
    library: HistoryLibrary,
    period: HistoryPeriod,
    sort: HistorySort,
    markPercent: Float,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<HistoryTitle> {
    val words = searchKey(query).split(' ').filter { it.isNotEmpty() }
    val since = period.since(now, zone)
    val list = filter { t ->
        (since == null || t.watchedAt >= since) &&
            t.matches(progress, markPercent) &&
            t.matches(library) &&
            (words.isEmpty() || titleMatches(t.title, words))
    }
    return when (sort) {
        HistorySort.RECENT -> list.sortedByDescending { it.watchedAt }
        HistorySort.OLDEST -> list.sortedBy { it.watchedAt }
        HistorySort.TITLE -> {
            val collator = Collator.getInstance(Locale.forLanguageTag("ru"))
            list.sortedWith { a, b -> collator.compare(a.title, b.title) }
        }
        HistorySort.PROGRESS -> list.sortedWith(
            compareByDescending<HistoryTitle> { it.seenProgress }.thenByDescending { it.watchedAt },
        )
    }
}
