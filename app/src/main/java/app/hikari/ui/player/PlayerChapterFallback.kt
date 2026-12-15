package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp

private val skipKinds = listOf(ChapterType.Opening, ChapterType.Ending, ChapterType.Recap)

private val TimeStamp.kind: ChapterType
    get() = if (type == ChapterType.MixedOp) ChapterType.Opening else type

// skippableAt leaves the last second alone: a shorter placeholder cannot supply a skip button.
private fun TimeStamp.usable(): Boolean =
    start.isFinite() && end.isFinite() && start >= 0 && end > start &&
        (type == ChapterType.Other || end - start > 1.0)

/** A source may mark just the credits or generic chapters, but not the opening. */
internal fun needsAniSkip(local: List<TimeStamp>): Boolean =
    skipKinds.any { kind -> local.none { it.kind == kind && it.usable() } }

/** Prefer each usable source mark independently. AniSkip times are already on the picture's clock. */
internal fun mergedChapters(local: List<TimeStamp>, aniSkip: List<TimeStamp>): List<TimeStamp> {
    if (local.isEmpty() && aniSkip.isEmpty()) return emptyList()
    val seen = mutableSetOf<ChapterType>()
    return buildList {
        for (mark in local) {
            if (!mark.usable()) continue
            // A release can split a recap or opening into several distinct intervals.
            seen.add(mark.kind)
            add(mark)
        }
        for (mark in aniSkip) {
            if (mark.kind in skipKinds && mark.usable() && seen.add(mark.kind)) add(mark)
        }
    }.distinct().sortedBy { it.start }
}
