package app.hikari.catalog

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlin.math.abs

/** One AniSkip mark: a part of the video it was made on, [episodeLength] seconds long (0 — unknown). */
data class SkipMark(
    val type: ChapterType,
    val start: Double,
    val end: Double,
    val episodeLength: Double,
)

/**
 * A hand correction for one dub of a title: [lead] — seconds the dub has before the opening compared with the video
 * AniSkip was marked on (its own intro, a banner), [tail] — seconds it has after the ending (its own credits).
 * Null — guessed by the video's length.
 */
data class SkipShift(val lead: Double? = null, val tail: Double? = null) {
    val isEmpty: Boolean get() = lead == null && tail == null
}

/**
 * Puts AniSkip marks on the video that is actually playing.
 *
 * AniSkip keeps absolute seconds marked on somebody's file (usually the Japanese release) together with that file's
 * length. A dub can add its own intro or a banner, or cut something, so the same moment comes at another second:
 * the marks are moved by the difference of the lengths, and a dub can be corrected by hand once for the whole title.
 */
object SkipAlign {
    /** Lengths this close are the same video: the marks are used as they are. */
    const val SAME_VIDEO_SEC = 2.0

    /** A bigger difference is another cut of the episode, not an intro or a banner: its marks would miss. */
    const val MAX_SHIFT_SEC = 150.0

    /** Parts shorter than this after clipping are not worth a skip button. */
    private const val MIN_PART_SEC = 5.0

    enum class How { AS_IS, GUESS, MANUAL }

    /** A mark placed on the video now playing: moved by [shift]; [delta] — how much longer this video is. */
    data class Part(val mark: SkipMark, val delta: Double, val shift: Double, val how: How) {
        val start: Double get() = mark.start + shift
        val end: Double get() = mark.end + shift
    }

    data class Placed(val parts: List<Part>, val stamps: List<TimeStamp>) {
        val opening: Part? get() = parts.firstOrNull { isOpening(it.mark.type) }
        val ending: Part? get() = parts.firstOrNull { it.mark.type == ChapterType.Ending }
    }

    fun isOpening(type: ChapterType): Boolean = type == ChapterType.Opening || type == ChapterType.MixedOp

    private fun kindOf(type: ChapterType): Int = when {
        isOpening(type) -> 0
        type == ChapterType.Ending -> 1
        else -> 2
    }

    /** How far the video a mark was made on is from ours; marks of an unknown length come after the known ones. */
    private fun distance(mark: SkipMark, lengthSec: Double): Double =
        if (mark.episodeLength > 0 && lengthSec > 0) abs(lengthSec - mark.episodeLength) else MAX_SHIFT_SEC - 1

    /** The marks for a video of [lengthSec]: per part, the one made on the closest length, moved to this video. */
    fun align(marks: List<SkipMark>, lengthSec: Double, shift: SkipShift = SkipShift()): Placed {
        val parts = marks.groupBy { kindOf(it.type) }
            .mapNotNull { (kind, list) ->
                val mark = list.minByOrNull { distance(it, lengthSec) } ?: return@mapNotNull null
                place(mark, kind, lengthSec, shift)
            }
            .sortedBy { it.start }
        val stamps = parts.mapNotNull { p ->
            val start = p.start.coerceAtLeast(0.0)
            val end = if (lengthSec > 0) p.end.coerceAtMost(lengthSec) else p.end
            if (end - start < MIN_PART_SEC) null
            else TimeStamp(start = start, end = end, name = AniSkip.chapterName(p.mark.type), type = p.mark.type)
        }
        return Placed(parts, stamps)
    }

    private fun place(mark: SkipMark, kind: Int, lengthSec: Double, shift: SkipShift): Part? {
        val known = mark.episodeLength > 0 && lengthSec > 0
        val delta = if (known) lengthSec - mark.episodeLength else 0.0
        // The opening and a recap come after the dub's intro; the ending — before its own credits.
        val manual = when (kind) {
            1 -> shift.tail?.let { delta - it }
            else -> shift.lead
        }
        if (manual != null) return Part(mark, delta, manual, How.MANUAL)
        if (abs(delta) > MAX_SHIFT_SEC) return null
        return if (abs(delta) <= SAME_VIDEO_SEC) Part(mark, delta, 0.0, How.AS_IS) else Part(mark, delta, delta, How.GUESS)
    }

    /**
     * The opening (or the [ending]) mark closest to a video of [lengthSec], moved by the lengths: a starting point
     * for a correction by hand when no mark fit the video.
     */
    fun nearest(marks: List<SkipMark>, lengthSec: Double, ending: Boolean): Part? {
        val mark = marks
            .filter { if (ending) it.type == ChapterType.Ending else isOpening(it.type) }
            .minByOrNull { distance(it, lengthSec) } ?: return null
        val delta = if (mark.episodeLength > 0 && lengthSec > 0) lengthSec - mark.episodeLength else 0.0
        return Part(mark, delta, delta, How.GUESS)
    }

    /** The correction that makes the opening start at [atSec]: the dub has that much before it. */
    fun leadFor(part: Part, atSec: Double): Double = atSec - part.mark.start

    /** The correction that makes the ending start at [atSec]: the rest of the length difference comes after it. */
    fun tailFor(part: Part, atSec: Double): Double = part.delta - (atSec - part.mark.start)
}

/** «+7 с», «−3 с», «0 с». */
fun signedSeconds(sec: Double): String {
    val r = Math.round(sec).toInt()
    return when {
        r > 0 -> "+" + r + " с"
        r < 0 -> "−" + (-r) + " с"
        else -> "0 с"
    }
}
