package app.hikari.ui.player

import kotlin.math.abs

/** Two resolutions within the opening only. A coarse result is a search hint, never a playback shift. */
internal object OpeningFrameSync {
    const val SCAN_LIMIT_MS = 40_000L
    const val MAX_LAG_MS = 8_000L
    const val REFINE_WINDOW_MS = 4_000L
    private const val COARSE_ERROR_MS = 1_250L
    private const val MAX_FINE_RESOLUTION_MS = 125L

    data class Candidate(val offsetMs: Long, val referenceAnchorMs: Long)

    fun coarse(reference: List<VideoFrame>, donor: List<VideoFrame>): Candidate? {
        if (!withinOpening(reference, SCAN_LIMIT_MS) || !withinOpening(donor, SCAN_LIMIT_MS)) return null
        val evidence = IncluderVisualFingerprint.matchOpeningEvidence(reference, donor, MAX_LAG_MS) ?: return null
        val match = evidence.match
        if (match.resolutionMs !in 650L..1_350L || match.matches < 4 || match.coverage < 0.45) return null
        val anchors = evidence.anchors.sorted()
        if (anchors.last() - anchors.first() < 4_000L) return null
        // Prefer a patch rich in distinctive anchors, not a held frame or the first cut at a boundary.
        val middle = anchors[anchors.size / 2]
        val half = REFINE_WINDOW_MS / 2
        val anchor = anchors.asSequence()
            .filter { it >= half && it + match.offsetMs >= half }
            .maxWithOrNull(compareBy<Long> { t -> anchors.count { abs(it - t) <= half } }
                .thenBy { -abs(it - middle) })
            ?: return null
        return Candidate(match.offsetMs, anchor)
    }

    /** Refined offsets still come from the actual presentation time of each source, not seek targets. */
    fun refine(reference: List<VideoFrame>, donor: List<VideoFrame>, candidate: Candidate): Long? {
        if (candidate.offsetMs !in -MAX_LAG_MS..MAX_LAG_MS ||
            candidate.referenceAnchorMs !in 0L..SCAN_LIMIT_MS) return null
        val limit = SCAN_LIMIT_MS
        if (!withinOpening(reference, limit) || !withinOpening(donor, limit)) return null
        // Exact seeks can return nearby PTS; they must still belong to the requested patch.
        val half = REFINE_WINDOW_MS / 2 + SYNC_FRAME_STEP_MS
        val donorAnchor = candidate.referenceAnchorMs + candidate.offsetMs
        if (reference.any { abs(it.timeMs - candidate.referenceAnchorMs) > half } ||
            donor.any { abs(it.timeMs - donorAnchor) > half }) return null
        val evidence = IncluderVisualFingerprint.matchOpeningEvidence(reference, donor, MAX_LAG_MS) ?: return null
        val result = evidence.match
        if (result.resolutionMs !in 1L..MAX_FINE_RESOLUTION_MS ||
            abs(result.offsetMs - candidate.offsetMs) > COARSE_ERROR_MS ||
            result.coverage < 0.45) return null
        // A clipped first frame has no confirmed onset. Require two independently timed changes.
        val first = evidence.onsets.minOrNull() ?: return null
        val last = evidence.onsets.maxOrNull() ?: return null
        if (last - first < 550L) return null
        return result.offsetMs
    }

    private fun withinOpening(frames: List<VideoFrame>, limitMs: Long) =
        frames.size in 4..40 &&
            frames.all { it.timeMs in 0L..limitMs } &&
            frames.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs }
}
