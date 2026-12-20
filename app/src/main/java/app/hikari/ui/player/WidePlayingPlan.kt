package app.hikari.ui.player

import kotlin.math.abs

/**
 * Acquisition geometry only. All spans are half-open on each stream's own presentation clock.
 * A scheduled interior interval is NOT proof that it is story footage, belongs to the same
 * episode, or that its audio follows the pictures. No lag is inferred from media durations.
 */
internal object WidePlayingPlan {
    const val RADIUS_MS = 60_000L
    const val WINDOW_MS = 18_000L
    const val COARSE_STEP_MS = 400L
    const val FINE_STEP_MS = 100L
    const val PAD_MS = 1_200L
    // Experimental Debug only. This is one logical scene and a single donor corridor.
    // It may be acquired in small physical pieces under the existing per-read limits.
    const val SINGLE_WINDOW_MS = 39_200L
    const val SINGLE_PICTURE_PART_MS = 10_800L
    const val SINGLE_DONOR_CORRIDOR_MS = SINGLE_WINDOW_MS + 2 * RADIUS_MS
    const val FAST_DONOR_CORRIDOR_MS = SINGLE_PICTURE_PART_MS + 2 * RADIUS_MS
    private const val MIN_START_GAP_MS = WINDOW_MS + 10_000L + 2 * PAD_MS
    private const val MAX_PTS_MS = 1_000_000_000L // accepted PTS domain of WideCoarse
    private const val AVOID_INTRO_MS = 150_000L
    private const val AVOID_CREDITS_MS = 90_000L

    data class Span(val startMs: Long, val endExclusiveMs: Long) {
        init { require(startMs >= 0 && startMs < endExclusiveMs && endExclusiveMs <= MAX_PTS_MS) }
        val lengthMs: Long get() = endExclusiveMs - startMs

        /** All fragment requests have the same phase on the original donor clock. Three
         * shared slots allow a decoder to miss the first/last sample without opening a new job. */
        fun coarseDonorChunks(maxMs: Long = 40_000L): List<Span> {
            require(maxMs in 1_600L..40_000L)
            if (lengthMs <= maxMs) return listOf(this)
            val overlap = 3L
            val bins = (lengthMs - 1) / COARSE_STEP_MS + 1
            val capacity = maxMs / COARSE_STEP_MS
            val count = (bins - overlap - 1) / (capacity - overlap) + 1
            require(count <= 1_024) { "unbounded capture schedule" }
            val total = bins + (count - 1) * overlap
            var start = startMs
            return List(count.toInt()) { i ->
                val part = total / count + if (i < total % count) 1 else 0
                val end = minOf(endExclusiveMs, start + part * COARSE_STEP_MS)
                Span(start, end).also { start += (part - overlap) * COARSE_STEP_MS }
            }
        }

        /** Covers this span once. Interior boundaries stay on the original sampling lattice.
         * Evenly divide bins so a decoder is never opened for a one-bin tail after a full chunk. */
        fun chunks(maxMs: Long, stepMs: Long): List<Span> {
            require(stepMs in 1..maxMs && maxMs <= MAX_PTS_MS)
            if (lengthMs <= maxMs) return listOf(this)
            val bins = (lengthMs - 1) / stepMs + 1
            val binsPerChunk = maxMs / stepMs
            val count = (bins - 1) / binsPerChunk + 1
            require(count <= 1_024) { "unbounded capture schedule" }
            var cursor = startMs
            return List(count.toInt()) { i ->
                val partBins = bins / count + if (i < bins % count) 1 else 0
                val end = if (i.toLong() == count - 1) endExclusiveMs else cursor + partBins * stepMs
                Span(cursor, end).also { cursor = end }
            }
        }
    }

    /**
     * Merge observations by requested slot, without substituting a request for the decoded PTS.
     * Each row is checked in its own decode order before deduplication (never sort a clock reset
     * away). Fragment edges are validated on the assembled corridor, not discarded before a
     * neighbouring decoder has had a chance to supply the actual missing frame.
     */
    fun mergeCoarseDonorFrames(corridor: Span, chunks: List<Span>, rows: List<List<VideoFrame>>): List<VideoFrame>? =
        mergeObservedSparseParts(corridor, chunks, rows, WINDOW_MS + 2 * RADIUS_MS)

    /** Experimental spans use the existing actual-PTS/slot/seam checks, not synthetic rows. */
    fun mergeSinglePassFrames(
        corridor: Span, chunks: List<Span>, rows: List<List<VideoFrame>>,
    ): List<VideoFrame>? {
        val maxPartMs = when (corridor.lengthMs) {
            SINGLE_WINDOW_MS -> SINGLE_PICTURE_PART_MS
            SINGLE_DONOR_CORRIDOR_MS -> 40_000L
            else -> return null
        }
        if (chunks != corridor.coarseDonorChunks(maxMs = maxPartMs)) return null
        return mergeObservedSparseParts(corridor, chunks, rows, corridor.lengthMs)
    }

    /** One decoder epoch over the full Fast Wide corridor, with the same actual PTS rules. */
    fun singleFastDonorFrames(corridor: Span, rows: List<VideoFrame>): List<VideoFrame>? =
        if (corridor.lengthMs == FAST_DONOR_CORRIDOR_MS)
            mergeObservedSparseParts(
                corridor, listOf(corridor), listOf(rows), FAST_DONOR_CORRIDOR_MS, maxPartMs = FAST_DONOR_CORRIDOR_MS,
            )
        else null

    private fun mergeObservedSparseParts(
        corridor: Span, chunks: List<Span>, rows: List<List<VideoFrame>>, maxCorridorMs: Long,
        maxPartMs: Long = 40_000L,
    ): List<VideoFrame>? {
        if (corridor.lengthMs > maxCorridorMs || chunks.isEmpty() || chunks.size > 1_024 ||
            rows.size != chunks.size || chunks.first().startMs != corridor.startMs ||
            chunks.last().endExclusiveMs != corridor.endExclusiveMs) return null

        data class Seen(val frame: VideoFrame, val owners: MutableSet<Int>)
        val bySlot = sortedMapOf<Long, Seen>()
        for ((i, part) in chunks.withIndex()) {
            if (part.lengthMs !in 1_000L..maxPartMs || part.startMs < corridor.startMs ||
                part.endExclusiveMs > corridor.endExclusiveMs ||
                (part.startMs - corridor.startMs) % COARSE_STEP_MS != 0L || rows[i].isEmpty()) return null
            if (i > 0) {
                val previous = chunks[i - 1]
                if (previous.startMs >= part.startMs || previous.endExclusiveMs >= part.endExclusiveMs ||
                    previous.endExclusiveMs - part.startMs !in setOf(800L, 1_200L)) return null
            }
            var lastRequest = -1L
            var lastPts = -1L
            for (f in rows[i]) {
                val q = f.requestedTimeMs ?: return null
                if (q !in part.startMs until part.endExclusiveMs || (q - part.startMs) % COARSE_STEP_MS != 0L ||
                    q <= lastRequest || f.timeMs <= lastPts || f.timeMs !in part.startMs until part.endExclusiveMs ||
                    abs(f.timeMs - q) > 150L || f.width != 32 || f.height != 32 || f.luma.size != 1_024) return null
                lastRequest = q
                lastPts = f.timeMs
                val old = bySlot[q]
                when {
                    old == null -> bySlot[q] = Seen(f, mutableSetOf(i))
                    old.frame.timeMs == f.timeMs -> {
                        if (!old.frame.luma.contentEquals(f.luma)) return null
                        old.owners.add(i)
                    }
                    // Both are real frames. Prefer the one closer to the request, then earlier PTS.
                    abs(f.timeMs - q) < abs(old.frame.timeMs - q) ||
                        (abs(f.timeMs - q) == abs(old.frame.timeMs - q) && f.timeMs < old.frame.timeMs) ->
                        bySlot[q] = Seen(f, mutableSetOf(i))
                }
            }
        }

        val bins = (corridor.lengthMs - 1) / COARSE_STEP_MS + 1
        val samples = bySlot.values.toList()
        if (samples.size * 100L < bins * 75L || samples.first().frame.timeMs - corridor.startMs > 550L ||
            corridor.endExclusiveMs - 1 - samples.last().frame.timeMs > 550L) return null
        var holes = 0
        var previousHole = false
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            val b = samples[i]
            val gap = b.frame.timeMs - a.frame.timeMs
            val dq = b.frame.requestedTimeMs!! - a.frame.requestedTimeMs!!
            if (gap !in 1L..1_000L || dq !in COARSE_STEP_MS..2 * COARSE_STEP_MS) return null
            val hole = dq > COARSE_STEP_MS
            if (hole) {
                // A missing slot is not an observation. Keep a maximum of two isolated holes;
                // never use the allowance to join two unbridged decoder epochs across a seam.
                if (previousHole || ++holes > 2 || a.owners.none { it in b.owners }) return null
            }
            previousHole = hole
        }
        // WideCoarse skips interpolation over >780 ms; these returned frames retain the hole.
        return samples.map { it.frame }
    }

    data class SinglePlan internal constructor(val picture: Span, val donorCoarse: Span) {
        val minCandidateMs: Long get() = -RADIUS_MS
        val maxCandidateMs: Long get() = RADIUS_MS
        val picturePieces: List<Span> = picture.coarseDonorChunks(maxMs = SINGLE_PICTURE_PART_MS)
        val donorPieces: List<Span> = donorCoarse.coarseDonorChunks()
    }

    /**
     * Debug one-wide-pass geometry. Keep the entire search corridor in the timeline's
     * interior on both clocks. Unlike build(), deliberately do not fall back into intros or
     * credits on short sources. An interior location is not proof of distinct story content;
     * the learned matcher still needs three genuine, temporally separated matches.
     */
    fun buildSingle(currentMs: Long, pictureDurationMs: Long, donorDurationMs: Long): SinglePlan? {
        if (pictureDurationMs !in SINGLE_WINDOW_MS..MAX_PTS_MS ||
            donorDurationMs !in SINGLE_WINDOW_MS..MAX_PTS_MS ||
            currentMs !in 0 until pictureDurationMs) return null
        val low = AVOID_INTRO_MS + RADIUS_MS
        val high = minOf(
            pictureDurationMs - AVOID_CREDITS_MS - SINGLE_WINDOW_MS,
            donorDurationMs - AVOID_CREDITS_MS - RADIUS_MS - SINGLE_WINDOW_MS,
        )
        if (high < low) return null
        val start = (currentMs - SINGLE_WINDOW_MS / 2).coerceIn(low, high)
        val end = start + SINGLE_WINDOW_MS
        return SinglePlan(Span(start, end), Span(start - RADIUS_MS, end + RADIUS_MS))
    }

    /** User-paused lookup: one short picture capture and a full signed donor corridor.
     * Scene choice is geometry only; no timing information is inferred from duration. */
    fun buildFast(currentMs: Long, pictureDurationMs: Long, donorDurationMs: Long): SinglePlan? {
        val window = SINGLE_PICTURE_PART_MS
        if (pictureDurationMs !in window..MAX_PTS_MS || donorDurationMs !in (window + 2 * RADIUS_MS)..MAX_PTS_MS ||
            currentMs !in 0 until pictureDurationMs) return null
        val allowedHigh = minOf(pictureDurationMs - window, donorDurationMs - RADIUS_MS - window)
        if (allowedHigh < RADIUS_MS) return null
        val interiorLow = AVOID_INTRO_MS + RADIUS_MS
        val interiorHigh = minOf(pictureDurationMs - AVOID_CREDITS_MS - window,
            donorDurationMs - AVOID_CREDITS_MS - RADIUS_MS - window)
        val start = if (interiorHigh >= interiorLow)
            (currentMs - window / 2).coerceIn(interiorLow, interiorHigh)
        else (currentMs - window / 2).coerceIn(RADIUS_MS, allowedHigh)
        return SinglePlan(Span(start, start + window), Span(start - RADIUS_MS, start + window + RADIUS_MS))
    }

    data class Scene(val picture: Span, val donorCoarse: Span)
    data class DenseScene(val picture: Span, val donor: Span)
    class Plan internal constructor(
        val scenes: List<Scene>,
        val pictureDurationMs: Long,
        val donorDurationMs: Long,
        val minCandidateMs: Long,
        val maxCandidateMs: Long,
    )

    /** Pick two independent targets once, before looking at any images or lag guesses. */
    fun build(currentMs: Long, pictureDurationMs: Long, donorDurationMs: Long): Plan? {
        if (pictureDurationMs !in WINDOW_MS..MAX_PTS_MS || donorDurationMs !in WINDOW_MS..MAX_PTS_MS ||
            currentMs !in 0 until pictureDurationMs) return null
        val videoLast = pictureDurationMs - WINDOW_MS
        val donorLast = donorDurationMs - WINDOW_MS
        if (minOf(videoLast, donorLast) < MIN_START_GAP_MS) return null

        // Preserve the full signed band if possible. With a short source maximize symmetric
        // coverage without pretending that negative time, or footage beyond the end, exists.
        val radius = minOf(RADIUS_MS, (donorLast - MIN_START_GAP_MS) / 2, videoLast - MIN_START_GAP_MS)
        val firstAllowed = radius
        val lastAllowed = minOf(videoLast, donorLast - radius)
        // Prefer normal episode bodies on BOTH clocks for every candidate, then on the picture
        // alone. For short fixtures/short films only use actual timeline and independence bounds.
        val domains = listOf(
            maxOf(firstAllowed, AVOID_INTRO_MS + RADIUS_MS) to
                minOf(lastAllowed, videoLast - AVOID_CREDITS_MS, donorLast - AVOID_CREDITS_MS - RADIUS_MS),
            maxOf(firstAllowed, AVOID_INTRO_MS) to minOf(lastAllowed, videoLast - AVOID_CREDITS_MS),
            firstAllowed to lastAllowed,
        )
        val (low, high) = domains.first { (lo, hi) -> hi - lo >= MIN_START_GAP_MS }
        var first = (currentMs - WINDOW_MS / 2).coerceIn(low, high)
        if (first - low < MIN_START_GAP_MS && high - first < MIN_START_GAP_MS) {
            // Midpoint of a short but sufficient domain may leave no second full window on either side.
            first = if (first - low <= high - first) high - MIN_START_GAP_MS else low + MIN_START_GAP_MS
        }
        val width = high - low
        val preferredGap = minOf(120_000L, maxOf(first - low, high - first))
        val other = listOf(low + width / 2, low + width / 4, high - width / 4, low, high)
            .first { abs(it - first) >= preferredGap }
        val scenes = listOf(first, other).sorted().map { start ->
            val end = start + WINDOW_MS
            Scene(
                Span(start, end),
                Span(maxOf(0L, start - RADIUS_MS), minOf(donorDurationMs, end + RADIUS_MS)),
            )
        }
        return Plan(scenes, pictureDurationMs, donorDurationMs,
            maxOf(-RADIUS_MS, -scenes.first().picture.startMs),
            minOf(RADIUS_MS, donorDurationMs - scenes.last().picture.endExclusiveMs))
    }

    /**
     * Reacquire on the ORIGINAL donor clock around a visual proposal. Positive means donor PTS
     * is later than picture PTS. A clipped required core is not valid; only optional padding may
     * be clipped. The caller must pass actual decoded PTS, never these schedule coordinates,
     * to the fine matcher.
     */
    fun refine(plan: Plan, candidateMs: Long): List<DenseScene>? {
        if (candidateMs !in plan.minCandidateMs..plan.maxCandidateMs) return null
        return plan.scenes.map { s ->
            val from = s.picture.startMs + candidateMs
            val to = s.picture.endExclusiveMs + candidateMs
            if (from < 0 || to > plan.donorDurationMs) return null
            DenseScene(s.picture, Span(maxOf(0L, from - PAD_MS), minOf(plan.donorDurationMs, to + PAD_MS)))
        }
    }
}
