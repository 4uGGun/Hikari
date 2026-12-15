package app.hikari.ui.player

import kotlin.math.abs

/** Fuses independent windows, not the individual frames or audio landmarks of one match. */
internal object IncluderHybridSync {
    const val MIN_SCENE_GAP_MS = 60_000L
    private const val MAX_VISUAL_STEP_MS = 100L
    private const val NOISE_MS = 40L

    enum class Modality { AUDIO, VIDEO }

    /**
     * [sceneMs] is on the reference picture's clock. Positive [lagMs] means the dub event is later.
     * Scores are fractions: [coverage] of the overlap, [margin] over the next peak. [resolutionMs]
     * is the actual sample step, not an assumption that visual samples are frame-accurate.
     */
    data class Observation(
        val modality: Modality,
        val sceneMs: Long,
        val lagMs: Long,
        val confidence: Double,
        val coverage: Double,
        val margin: Double,
        val resolutionMs: Long,
    )

    sealed interface Decision
    data class Offset(val offsetMs: Long) : Decision
    /** Signed change in lag per million milliseconds. Diagnostic only: a fixed offset is unsafe. */
    data class Drift(val ppm: Double) : Decision
    data object Conflict : Decision
    data object Insufficient : Decision

    fun isStrong(observation: Observation): Boolean = with(observation) {
        if (sceneMs < 0 || lagMs !in -60_000L..60_000L) return@with false
        when (modality) {
            Modality.AUDIO -> resolutionMs in 1L..40L && confidence in 0.75..1.0 &&
                coverage in 0.50..1.0 && margin in 0.30..1.0
            Modality.VIDEO -> resolutionMs in 1L..1_000L && confidence in 0.77..1.0 &&
                coverage in 0.35..1.0 && margin in 0.16..1.0
        }
    }

    /** PCM has a separate reliability test; do not make up landmark scores for it. */
    data class Pcm(val sceneMs: Long, val lagMs: Long, val strong: Boolean)

    // A landmark that passed the matcher's uniqueness/coverage checks can confirm a better
    // measurement in a different window. Two marginal readings must never confirm each other.
    private fun usable(o: Observation): Boolean = with(o) {
        if (sceneMs < 0 || lagMs !in -60_000L..60_000L) return@with false
        when (modality) {
            Modality.AUDIO -> resolutionMs in 1L..40L && confidence in 0.60..1.0 &&
                coverage in 0.50..1.0 && margin in 0.30..1.0
            Modality.VIDEO -> resolutionMs in 1L..1_000L && confidence in 0.65..1.0 &&
                coverage in 0.30..1.0 && margin in 0.15..1.0
        }
    }

    private data class Reading(
        val modality: Modality, val sceneMs: Long, val lagMs: Long, val tolerance: Long,
        val weight: Double, val strong: Boolean,
    ) {
        fun agrees(other: Reading): Boolean =
            abs(lagMs - other.lagMs) <= maxOf(tolerance, other.tolerance)
    }

    private val Observation.tolerance get() = maxOf(NOISE_MS, resolutionMs)

    fun vetoes(observation: Observation, offsetMs: Long): Boolean =
        isStrong(observation) && abs(observation.lagMs.toDouble() - offsetMs) > observation.tolerance

    fun decide(
        observations: List<Observation>,
        pcm: List<Pcm> = emptyList(),
        openingTimes: Set<Long> = emptySet(),
    ): Decision {
        val readings = buildList {
            for (o in observations) if (usable(o)) {
                add(Reading(o.modality, o.sceneMs, o.lagMs, o.tolerance,
                    o.confidence * o.coverage * (1.0 + o.margin) / o.tolerance, isStrong(o)))
            }
            for (p in pcm) if (p.sceneMs >= 0 && p.lagMs in -60_000L..60_000L) {
                add(Reading(Modality.AUDIO, p.sceneMs, p.lagMs, NOISE_MS, 0.5 / NOISE_MS, p.strong))
            }
        }
        val reliable = readings.filter { it.strong }.sortedWith(
            compareBy<Reading> { it.sceneMs }.thenBy { it.modality }.thenByDescending { it.weight },
        )
        // Check before thinning: two detectors on the same window cannot outvote a conflicting cut.
        for (i in reliable.indices) {
            for (j in 0 until i) {
                if (!reliable[i].agrees(reliable[j])) return estimateDrift(reliable) ?: Conflict
            }
        }

        // Even a perfectly matched opening may belong to another episode. A real story anchor
        // is mandatory, and a second independent scene must confirm its offset.
        val anchors = reliable.filter { it.sceneMs !in openingTimes }
        if (anchors.isEmpty()) return Insufficient
        val confirmed = readings.filter { candidate ->
            anchors.any { abs(it.sceneMs - candidate.sceneMs) >= MIN_SCENE_GAP_MS } &&
                reliable.all(candidate::agrees)
        }
        if (confirmed.isEmpty()) return Insufficient

        // Visual confirmation never rounds a precise audio lag to the capture grid. A coarse
        // picture alone cannot supply either of the two required frame-accurate windows.
        val audio = reliable.filter { it.modality == Modality.AUDIO }
        val candidates = if (audio.isNotEmpty()) audio else {
            val precise = confirmed.filter { it.modality == Modality.VIDEO && it.tolerance <= MAX_VISUAL_STEP_MS }
            val twoPrecise = anchors.any { anchor ->
                anchor.tolerance <= MAX_VISUAL_STEP_MS &&
                    precise.any { abs(it.sceneMs - anchor.sceneMs) >= MIN_SCENE_GAP_MS }
            }
            if (!twoPrecise) return Insufficient
            reliable.filter { it.tolerance <= MAX_VISUAL_STEP_MS }
        }
        val windows = independent(candidates)
        return Offset(median(windows.map { Vote(it.lagMs.toDouble(), it.weight) }).toLong())
    }

    /** One vote per well-separated window, even if an opening was sampled repeatedly. */
    private fun independent(sorted: List<Reading>): List<Reading> = buildList {
        for (sample in sorted) {
            if (isEmpty() || sample.sceneMs - last().sceneMs >= MIN_SCENE_GAP_MS) add(sample)
        }
    }

    private data class Vote(val value: Double, val weight: Double)

    private fun median(votes: List<Vote>): Double {
        val sorted = votes.sortedBy { it.value }
        var remaining = sorted.sumOf { it.weight } / 2
        for (vote in sorted) {
            remaining -= vote.weight
            if (remaining <= 0.0) return vote.value
        }
        return sorted.last().value
    }

    /** Weighted Theil-Sen slope. A step, plateau or other incompatible window is not linear drift. */
    private fun estimateDrift(reliable: List<Reading>): Drift? {
        val windows = independent(reliable)
        if (windows.size < 3) return null
        val first = windows.first()
        val last = windows.last()
        // A genuine middle measurement must distinguish the two ends from a single cut.
        if (windows.none { middle ->
                abs(middle.lagMs - first.lagMs) > maxOf(middle.tolerance, first.tolerance) &&
                    abs(middle.lagMs - last.lagMs) > maxOf(middle.tolerance, last.tolerance)
            }
        ) return null
        val slopes = buildList {
            for (i in windows.indices) {
                val a = windows[i]
                for (j in 0 until i) {
                    val b = windows[j]
                    val elapsed = a.sceneMs - b.sceneMs
                    add(Vote((a.lagMs - b.lagMs).toDouble() / elapsed, minOf(a.weight, b.weight)))
                }
            }
        }
        val slope = median(slopes)
        fun intercept(sample: Reading) = sample.lagMs - slope * (sample.sceneMs - first.sceneMs)
        val base = median(windows.map { Vote(intercept(it), it.weight) })
        // Two independently sampled videos can differ by one full capture step, not half a step.
        for (sample in reliable) {
            val tolerance = if (sample.modality == Modality.VIDEO) sample.tolerance.toDouble() else NOISE_MS / 2.0
            if (abs(intercept(sample) - base) > tolerance) return null
        }
        return Drift(slope * 1_000_000.0)
    }
}
