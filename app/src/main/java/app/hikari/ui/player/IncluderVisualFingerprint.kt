package app.hikari.ui.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

internal const val SYNC_FRAME_STEP_MS = 100L

/** Actual presentation time and unsigned Y samples. The seek target is separate cadence evidence. */
internal data class VideoFrame(
    val timeMs: Long, val luma: ByteArray, val width: Int = 32, val height: Int = 32,
    val requestedTimeMs: Long? = null,
)

/** A positive offset means the copy carrying the dub shows the same event later. */
internal data class VisualMatch(
    val offsetMs: Long,
    val confidence: Double,
    val matches: Int,
    val coverage: Double,
    val margin: Double,
    val resolutionMs: Long,
)

/** Compare short samples, never whole episodes. The sampling interval is not audio-level precision. */
internal object IncluderVisualFingerprint {
    private const val SIZE = 32
    // Mask logos and subtitles on the 32×32 grid. The retained rows keep their DCT
    // coordinates: stretching them back to full height amplifies small differences in crop.
    private const val TOP = 5
    private const val HEIGHT = 20
    private const val BAND = 8
    private const val MIN_MATCHES = 4
    private const val MAX_FRAMES = 192
    private const val MAX_FRAME_TIME_MS = 1_000_000_000_000L
    private const val MIN_DENSE_CAPTURE_FRAMES = 8
    private const val FRAME_QUANTIZATION_MS = 45L // Slightly more than one 23.976 fps frame.
    private val basis = Array(BAND) { k ->
        DoubleArray(SIZE) { x ->
            cos(PI * (x + 0.5) * k / SIZE) * if (k == 0) 1.0 / sqrt(2.0) else 1.0
        }
    }

    private data class Print(val time: Long, val bits: Long, val reliable: Long) {
        fun distance(other: Print): Double {
            val mask = reliable and other.reliable
            val support = mask.countOneBits()
            if (support < 24) return 1.0
            return ((bits xor other.bits) and mask).countOneBits().toDouble() / support
        }
    }

    /** Normalize frame size, not the observed presentation time. No Android bitmap dependency. */
    private fun pixels(frame: VideoFrame): DoubleArray? {
        val w = frame.width
        val h = frame.height
        if (w !in BAND..8192 || h !in BAND..8192 || frame.luma.size != w * h) return null
        fun sample(x: Int, y: Int) = (frame.luma[y * w + x].toInt() and 255).toDouble()
        if (w == SIZE && h == SIZE) return DoubleArray(SIZE * HEIGHT) {
            sample(it % SIZE, TOP + it / SIZE)
        }
        return DoubleArray(SIZE * HEIGHT) { i ->
            val x = ((i % SIZE + 0.5) * w / SIZE - 0.5).coerceIn(0.0, w - 1.0)
            val y = ((TOP + i / SIZE + 0.5) * h / SIZE - 0.5).coerceIn(0.0, h - 1.0)
            val x0 = x.toInt()
            val y0 = y.toInt()
            val x1 = minOf(x0 + 1, w - 1)
            val y1 = minOf(y0 + 1, h - 1)
            val dx = x - x0
            val dy = y - y0
            val top = sample(x0, y0) * (1 - dx) + sample(x1, y0) * dx
            val bottom = sample(x0, y1) * (1 - dx) + sample(x1, y1) * dx
            top * (1 - dy) + bottom * dy
        }
    }

    /** Separable low-frequency DCT-II. Ignore DC, and mask coefficients near the median:
     * their sign is more likely to describe codec noise than the drawing. */
    private fun fingerprint(frame: VideoFrame): Print? {
        val pixels = pixels(frame) ?: return null
        val mean = pixels.average()
        var energy = 0.0
        for (i in pixels.indices) {
            pixels[i] -= mean
            energy += pixels[i] * pixels[i]
        }
        if (energy < 25.0 * pixels.size) return null // Blank frames and near-black noise.
        val rows = DoubleArray(HEIGHT * BAND)
        for (y in 0 until HEIGHT) for (u in 0 until BAND) {
            var sum = 0.0
            for (x in 0 until SIZE) sum += pixels[y * SIZE + x] * basis[u][x]
            rows[y * BAND + u] = sum
        }
        val ac = DoubleArray(BAND * BAND - 1) { i ->
            val u = (i + 1) % BAND
            val v = (i + 1) / BAND
            var sum = 0.0
            for (y in 0 until HEIGHT) sum += rows[y * BAND + u] * basis[v][y + TOP]
            sum
        }
        val threshold = ac.sortedArray()[ac.size / 2]
        val noise = maxOf(1e-6, ac.maxOf { abs(it) } * 0.03)
        var bits = 0L
        var reliable = 0L
        for (i in ac.indices) {
            if (ac[i] > threshold) bits = bits or (1L shl i)
            if (abs(ac[i] - threshold) > noise) reliable = reliable or (1L shl i)
        }
        if (reliable.countOneBits() < 24) return null
        return Print(frame.timeMs, bits, reliable)
    }

    private data class Sequence(val prints: List<Print>, val step: Long, val start: Long, val end: Long) {
        fun overlapping(other: Sequence, lag: Long, slack: Long): Int =
            prints.count { it.time + lag in (other.start - slack)..(other.end + slack) }
    }

    /**
     * A truncated, dense 100 ms capture can look slightly slower on the encoded frame grid
     * (e.g. 104 ms at 24 fps). Use the known cadence only when every consecutive target was
     * reached within one source frame. Missing seeks, accumulated drift and untagged samples
     * keep their measured resolution. The matching votes still use the real PTS.
     */
    private fun isDenseCapture(frames: List<VideoFrame>): Boolean {
        if (frames.size < MIN_DENSE_CAPTURE_FRAMES) return false
        var previousTarget: Long? = null
        var earliestError = 0L
        var latestError = 0L
        for (frame in frames) {
            val target = frame.requestedTimeMs ?: return false
            if (target !in 0L..MAX_FRAME_TIME_MS ||
                previousTarget?.let { target - it != SYNC_FRAME_STEP_MS } == true
            ) return false
            val error = frame.timeMs - target
            earliestError = minOf(earliestError, error)
            latestError = maxOf(latestError, error)
            if (latestError - earliestError > FRAME_QUANTIZATION_MS) return false
            previousTarget = target
        }
        return true
    }

    private fun sequence(frames: List<VideoFrame>): Sequence? {
        if (frames.size !in MIN_MATCHES..MAX_FRAMES) return null
        val ordered = frames.sortedBy { it.timeMs }.distinctBy { it.timeMs }
        if (ordered.size < MIN_MATCHES || ordered.any { it.timeMs !in -MAX_FRAME_TIME_MS..MAX_FRAME_TIME_MS }) return null
        // Average a short run of PTS before taking the median: 25 fps often alternates
        // 80 and 120 ms for a genuine 100 ms sampler. Preserve gaps from missed samples.
        val stride = minOf(10, ordered.size / 3)
        val spans = List(ordered.size - stride) { i -> ordered[i + stride].timeMs - ordered[i].timeMs }.sorted()
        val measuredStep = (spans[spans.size / 2] + stride / 2) / stride
        val step = if (measuredStep > SYNC_FRAME_STEP_MS && isDenseCapture(ordered)) SYNC_FRAME_STEP_MS else measuredStep
        val distinct = mutableListOf<Print>()
        for (frame in ordered) {
            val next = fingerprint(frame) ?: continue
            // A held drawing counts once, regardless of frame rate. Keep its onset, not a random duplicate.
            if (distinct.isEmpty() || distinct.last().distance(next) > 0.18) distinct += next
        }
        if (distinct.size < MIN_MATCHES) return null
        return Sequence(distinct, step, ordered.first().timeMs, ordered.last().timeMs)
    }

    private class Nearest {
        var index = -1
        var best = Double.POSITIVE_INFINITY
        var second = Double.POSITIVE_INFINITY

        fun offer(i: Int, distance: Double) {
            if (distance < best) {
                second = best
                best = distance
                index = i
            } else if (distance < second) second = distance
        }

        fun unique() = best <= 0.18 && second - best >= 0.035
    }

    private data class Vote(val time: Long, val lag: Long, val distance: Double, val onset: Boolean)

    /** Reciprocal neighbours enforce one-to-one votes. A loop with multiple equal offsets is not evidence. */
    private fun votes(a: List<Print>, b: List<Print>, limit: Long): List<Vote> {
        val left = Array(a.size) { Nearest() }
        val right = Array(b.size) { Nearest() }
        for (i in a.indices) for (j in b.indices) {
            val distance = a[i].distance(b[j])
            left[i].offer(j, distance)
            right[j].offer(i, distance)
        }
        return a.indices.mapNotNull { i ->
            val nearest = left[i]
            if (!nearest.unique()) return@mapNotNull null
            val j = nearest.index
            if (right[j].index != i || !right[j].unique()) return@mapNotNull null
            val lag = b[j].time - a[i].time
            if (abs(lag) <= limit) Vote(a[i].time, lag, nearest.best, i > 0 && j > 0) else null
        }.sortedBy { it.lag }
    }

    /** One source may sample a scene cut just before the other. Allow adjacent time bins, not a second edit. */
    private fun peak(votes: List<Vote>, width: Long): List<Vote> {
        var first = 0
        var best = emptyList<Vote>()
        for (last in votes.indices) {
            while (votes[last].lag - votes[first].lag > width) first++
            if (last - first + 1 > best.size) best = votes.subList(first, last + 1)
        }
        return best
    }

    // The opening-only policy needs actual matched points to choose a short refinement window.
    internal data class OpeningEvidence(val match: VisualMatch, val anchors: List<Long>, val onsets: List<Long>)

    fun match(picture: List<VideoFrame>, audio: List<VideoFrame>, maxLagMs: Long = 12_000L): VisualMatch? =
        matchOpeningEvidence(picture, audio, maxLagMs)?.match

    internal fun matchOpeningEvidence(
        picture: List<VideoFrame>, audio: List<VideoFrame>, maxLagMs: Long,
    ): OpeningEvidence? {
        if (maxLagMs < 0) return null
        val a = sequence(picture) ?: return null
        val b = sequence(audio) ?: return null
        val step = maxOf(a.step, b.step)
        val width = step + minOf(45L, step / 3)
        val all = votes(a.prints, b.prints, maxLagMs)
        val best = peak(all, width)
        if (best.size < MIN_MATCHES) return null
        val mid = best.size / 2
        val offset = (best[mid].lag + best[(best.size - 1) / 2].lag) / 2
        // With a large lag, only the intersecting part could possibly agree. Never
        // count non-overlapping frames as misses; four independent cuts are still required.
        val start = maxOf(a.start, b.start - offset)
        val end = minOf(a.end, b.end - offset)
        val third = (end - start + 2 * step) / 3
        // Shared bumpers or one side of an edit are not sufficient. Require support
        // near both ends of the overlap, allowing for sampling jitter.
        if (best.none { it.time <= start + third } || best.none { it.time >= end - third }) return null
        val overlap = minOf(a.overlapping(b, offset, step), b.overlapping(a, -offset, step))
        val coverage = best.size.toDouble() / maxOf(best.size, overlap)
        if (coverage < 0.30) return null
        val others = all.filter { it.lag < best.first().lag || it.lag > best.last().lag }
        // A short second segment may only contribute one or two precise cuts. A leading
        // picture can be clipped by the capture boundary, so only compare actual onsets.
        val conflicting = others.filter { it.onset && abs(it.lag - offset) > 2 * step }
        if (conflicting.any { it.distance <= 0.035 } || peak(conflicting, width).size >= 2) return null
        val runner = peak(others, width)
        val margin = 1.0 - runner.size.toDouble() / best.size
        if (margin < 0.15 || (runner.size >= 3 && runner.size * 3 >= best.size)) return null
        val confidence = 0.55 * (1.0 - best.map { it.distance }.average()) + 0.30 * coverage + 0.15 * margin
        if (confidence < 0.65) return null
        return OpeningEvidence(
            VisualMatch(offset, confidence, best.size, coverage, margin, step),
            best.map { it.time }, best.filter { it.onset }.map { it.time },
        )
    }
}
