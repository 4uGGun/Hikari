package app.hikari.ui.player

import app.hikari.ui.player.IncluderSync.Scene
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlin.math.abs

/**
 * Select story evidence first, then an optional music anchor, then another independent story
 * region. A shared recap, opening or credits is not evidence that the underlying edit matches.
 * Time intervals are in the picture's timeline. Unknown duration never creates a fake end point.
 */
internal fun IncluderSync.syncScenes(
    position: Long,
    duration: Long,
    chapters: List<TimeStamp>,
    aniSkip: List<TimeStamp> = emptyList(),
): List<Scene> {
    val width = WINDOW_MS
    val known = duration > 0L
    val last = if (known) (duration - width).coerceAtLeast(0) else (Long.MAX_VALUE - width)
    fun valid(mark: TimeStamp) = mark.start.isFinite() && mark.end.isFinite() && mark.start >= 0 &&
        mark.end > mark.start && mark.end < Long.MAX_VALUE / 1_000.0 && (!known || mark.end * 1_000 <= duration)
    fun start(mark: TimeStamp) = (mark.start * 1_000).toLong()
    fun end(mark: TimeStamp) = (mark.end * 1_000).toLong()
    fun isOpening(mark: TimeStamp) = mark.type == ChapterType.Opening || mark.type == ChapterType.MixedOp
    fun full(mark: TimeStamp) = valid(mark) && end(mark) - start(mark) >= width
    val verified = aniSkip.firstOrNull { known && it.type == ChapterType.Opening && full(it) }
    val raw = verified ?: chapters.firstOrNull { isOpening(it) && full(it) }
    val opening = raw?.let {
        val center = start(it) + (end(it) - start(it)) / 2
        Scene(
            if (verified != null) "Опенинг AniSkip" else "Опенинг",
            (center - width / 2).coerceIn(0, last),
            aniSkipOpening = verified != null, isOpening = true,
        )
    }

    val marks = (chapters + aniSkip).filter {
        valid(it) && (isOpening(it) || it.type == ChapterType.Ending || it.type == ChapterType.Recap)
    }
    val blocked = buildList {
        marks.forEach { add(start(it) to end(it)) }
        // Without an ED marker, do not let the tail of a full episode supply story
        // corroboration. A shared OP and an unmarked ED can belong to different episodes.
        if (duration >= 8 * 60_000L && marks.none { it.type == ChapterType.Ending }) {
            add((duration - 90_000L) to duration)
        }
    }.sortedBy { it.first }
    val ranges = mutableListOf<LongRange>()
    var cursor = 0L
    val episodeEnd = if (known) duration else Long.MAX_VALUE
    for ((start, end) in blocked) {
        if (start - cursor >= width) ranges += cursor..(start - width).coerceAtMost(last)
        cursor = maxOf(cursor, end)
    }
    if (episodeEnd - cursor >= width) ranges += cursor..last
    if (known && duration < width && blocked.isEmpty()) ranges += 0L..0L
    val story = ranges.filterNot { it.isEmpty() }
    val wanted = (position.coerceAtLeast(0) - width / 3).coerceIn(0, last)
    fun near(target: Long): Long? = story.minByOrNull {
        abs(it.clamp(target) - target)
    }?.clamp(target)
    fun percent(fraction: Double): Long = ((duration * fraction).toLong() - width / 2).coerceIn(0, last)
    val proposed = buildList {
        near(wanted)?.let { add(Scene("Текущая сцена", it)) }
        opening?.let(::add)
        if (!known) return@buildList
        // Avoid generic OP/ED regions even when marks are unavailable.
        for ((label, fraction) in listOf("Середина серии" to 0.53, "Дальняя сцена" to 0.76, "Ранняя сцена" to 0.29)) {
            near(percent(fraction))?.let { add(Scene(label, it)) }
        }
        // A short story span may offer a valid edge that all nominal percentages missed.
        story.forEach { span ->
            add(Scene("Другая сцена", span.first))
            add(Scene("Другая сцена", span.last))
        }
    }
    val selected = mutableListOf<Scene>()
    val distinct = proposed.distinctBy { it.startMs }
    val gap = IncluderHybridSync.MIN_SCENE_GAP_MS
    for (scene in distinct) {
        if (selected.all { abs(it.startMs - scene.startMs) >= gap }) selected += scene
        if (selected.size == 4) break
    }
    // A close OP can offer fallback music, but is never mislabelled as independent story evidence.
    if (opening != null && opening !in selected && selected.all { abs(it.startMs - opening.startMs) >= width }) {
        if (selected.size == 4) selected.removeAt(3)
        selected += opening
    }
    return selected
}

private fun LongRange.clamp(value: Long) = value.coerceIn(first, last)
