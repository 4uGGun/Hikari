package app.hikari.ui.player

import kotlin.math.abs

/** Select among independently verified Wide estimates on the current playback route.
 * All values are absolute donor minus picture PTS, not increments. No tentative/raw
 * estimate is accepted; a Wide timeout or incomplete read never changes the sound. */
internal object OneTapOffsetDecision {
    private const val WIDE_RADIUS_MS = 60_000
    private const val SAME_OFFSET_MS = 120

    sealed interface Outcome {
        data class Apply(val offsetMs: Int) : Outcome
        data class Choose(val offsetsMs: List<Int>) : Outcome
        data object NoMatch : Outcome
    }

    /** The experimental button never opens the default route's alternatives chooser. */
    fun chooseSingleWide(finding: PlayingFinding): Outcome {
        val offset = finding.validOffsets.singleOrNull() ?: return Outcome.NoMatch
        return if (finding.v4Verified && finding.wideStatus == WideFindingStatus.UNIQUE &&
            offset in -WIDE_RADIUS_MS..WIDE_RADIUS_MS) Outcome.Apply(offset)
        else Outcome.NoMatch
    }

    fun choose(
        wideConfirmed: List<Int> = emptyList(),
        unresolvedConflict: Boolean = false,
        differentEdit: Boolean = false,
    ): Outcome {
        if (differentEdit || wideConfirmed.any { it !in -WIDE_RADIUS_MS..WIDE_RADIUS_MS }) return Outcome.NoMatch
        val estimates = wideConfirmed.distinct().sorted()
        if (estimates.isEmpty()) return Outcome.NoMatch

        // Bound each cluster by its full span, not by neighbor-to-neighbor gaps.
        val representatives = buildList {
            var from = 0
            while (from < estimates.size) {
                val low = estimates[from]
                var until = from + 1
                while (until < estimates.size && estimates[until] - low <= SAME_OFFSET_MS) until++
                val next = estimates.getOrNull(until)
                val centerTwice = low + estimates[until - 1]
                // Do not choose an inner representative that hides a separate next cluster.
                val eligible = estimates.subList(from, until)
                    .filter { next == null || next - it > SAME_OFFSET_MS }
                // Always select an actual estimate, never an average.
                add(eligible.minWith(compareBy<Int> { abs(2 * it - centerTwice) }.thenBy { it }))
                from = until
            }
        }
        return when {
            representatives.size > 1 -> Outcome.Choose(representatives)
            unresolvedConflict -> Outcome.NoMatch
            else -> Outcome.Apply(representatives.single())
        }
    }
}
