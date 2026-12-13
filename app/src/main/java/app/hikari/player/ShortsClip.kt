package app.hikari.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlin.math.roundToLong
import kotlin.random.Random

enum class ShortsLengthPreset(val seconds: Int, val title: String) {
    SHORT(30, "Короткие"),
    REGULAR(60, "Обычные"),
    MEDIUM(120, "Средние"),
    LONG(300, "Длинные");

    val durationMs: Long get() = seconds * 1_000L

    companion object {
        fun fromSeconds(seconds: Int): ShortsLengthPreset = entries.firstOrNull { it.seconds == seconds } ?: REGULAR
    }
}

/** A bounded piece of an episode used by the Shorts feed. */
data class ShortsClip(
    val startMs: Long,
    val endMs: Long,
) {
    init {
        require(startMs >= 0) { "Shorts clip start must be non-negative" }
        require(endMs > startMs) { "Shorts clip end must be after its start" }
    }

    val durationMs: Long get() = endMs - startMs

    fun contains(positionMs: Long): Boolean = positionMs in startMs until endMs
}

/** Picks a random, seekable-sized part of an episode while avoiding known intro and credits marks. */
object ShortsClipPicker {
    const val DEFAULT_CLIP_MS = 60_000L
    const val MIN_CLIP_MS = 10_000L
    const val MAX_CLIP_MS = 300_000L
    const val DEFAULT_EDGE_MARGIN_MS = 15_000L

    /**
     * Selects a start position from the episode's usable windows. [timestamps] are in seconds, as supplied by
     * source metadata and AniSkip. Openings, endings, recaps and mixed openings are excluded from those windows.
     * A null result means that the episode is too short or every possible window is marked as skippable.
     */
    fun pick(
        durationMs: Long,
        timestamps: List<TimeStamp> = emptyList(),
        clipDurationMs: Long = DEFAULT_CLIP_MS,
        edgeMarginMs: Long = DEFAULT_EDGE_MARGIN_MS,
        random: Random = Random.Default,
    ): ShortsClip? {
        if (durationMs <= 0) return null

        val requested = clipDurationMs.coerceIn(MIN_CLIP_MS, MAX_CLIP_MS)
        val clipLength = requested.coerceAtMost(durationMs)
        // A short episode should still produce a clip. Keep equal margins when possible, then reduce them.
        val margin = edgeMarginMs.coerceAtLeast(0).coerceAtMost(((durationMs - clipLength).coerceAtLeast(0)) / 2)
        val contentStart = margin
        val contentEnd = (durationMs - margin).coerceAtLeast(contentStart + clipLength)

        val blocked = timestamps
            .asSequence()
            .filter { it.type.isSkippable() }
            .mapNotNull { stamp ->
                if (!stamp.start.isFinite() || !stamp.end.isFinite()) return@mapNotNull null
                val start = (stamp.start * 1000.0).roundToLong().coerceIn(0, durationMs)
                val end = (stamp.end * 1000.0).roundToLong().coerceIn(0, durationMs)
                if (end > start) start until end else null
            }
            .sortedBy { it.first }
            .toList()

        val merged = buildList<LongRange> {
            for (interval in blocked) {
                val previous = lastOrNull()
                if (previous != null && interval.first <= previous.last + 1) {
                    removeAt(size - 1)
                    add(previous.first until maxOf(previous.last + 1, interval.last + 1))
                } else {
                    add(interval)
                }
            }
        }

        // Each range contains all valid clip starts, rather than all valid video positions.
        val windows = buildList {
            var cursor = contentStart
            for (interval in merged) {
                val blockStart = interval.first.coerceIn(contentStart, contentEnd)
                val blockEnd = (interval.last + 1).coerceIn(contentStart, contentEnd)
                val windowEnd = blockStart - clipLength
                if (windowEnd >= cursor) add(cursor..windowEnd)
                cursor = maxOf(cursor, blockEnd)
            }
            val lastEnd = contentEnd - clipLength
            if (lastEnd >= cursor) add(cursor..lastEnd)
        }.filter { it.first <= it.last }

        if (windows.isEmpty()) return null
        val totalPositions = windows.sumOf { it.last - it.first + 1 }
        var pick = random.nextLong(totalPositions)
        val start = windows.first { window ->
            if (pick < window.last - window.first + 1) return@first true
            pick -= window.last - window.first + 1
            false
        }.first + pick
        return ShortsClip(start, (start + clipLength).coerceAtMost(durationMs))
    }

    private fun ChapterType.isSkippable(): Boolean = when (this) {
        ChapterType.Opening, ChapterType.Ending, ChapterType.Recap, ChapterType.MixedOp -> true
        ChapterType.Other -> false
    }
}
