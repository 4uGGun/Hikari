package app.hikari.ui.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Local constellation fingerprints for two short, mono 16 kHz excerpts. No recording or index
 * survives the call. A positive offset means the same event occurs later in the dub.
 */
internal object IncluderAudioFingerprint {
    const val SAMPLE_RATE = 16_000
    private const val FFT = 512
    private const val HOP = 160 // 10 ms
    private const val STEP_MS = 10L
    private const val MIN_FRAMES = 300
    private const val MAX_FRAMES = 3000 // Bound memory independently of the caller.
    private const val FAN_OUT = 24
    private const val TIME_BITS = 12
    private const val TIME_MASK = (1 shl TIME_BITS) - 1
    private val edges = intArrayOf(6, 15, 27, 38, 51, 67, 85, 104, 127, 150, 181, 218)
    private val window = DoubleArray(FFT) { 0.5 - 0.5 * cos(2 * PI * it / FFT) }
    private val reverse = IntArray(FFT) { Integer.reverse(it) ushr 23 }
    private val cosine = DoubleArray(FFT / 2) { cos(2 * PI * it / FFT) }
    private val sine = DoubleArray(FFT / 2) { -sin(2 * PI * it / FFT) }

    data class Match(
        val offsetMs: Long,
        val confidence: Double,
        val anchors: Int,
        val coverageMs: Long,
        val margin: Double,
        val coverage: Double,
        val resolutionMs: Long = STEP_MS,
    )

    fun match(reference: FloatArray, dub: FloatArray, maxOffsetMs: Long = 8_000L): Match? {
        val n = minOf(reference.size / HOP, MAX_FRAMES)
        val m = minOf(dub.size / HOP, MAX_FRAMES)
        if (minOf(n, m) < MIN_FRAMES || maxOffsetMs < 0) return null
        val range = minOf(maxOffsetMs / STEP_MS, (maxOf(n, m) - MIN_FRAMES).toLong()).toInt()
        val a = fingerprints(reference, n)
        if (a.isEmpty()) return null
        val b = fingerprints(dub, m)
        if (b.isEmpty()) return null

        // Join unique (frequency A, frequency B, elapsed frames) hashes. One frame of timing
        // jitter is allowed. Recurrent hashes cannot tell us which repetition is playing.
        val votes = HashMap<Int, Int>()
        for (jitter in -1..1) {
            var j = 0
            for (i in a.indices) {
                val key = a[i] ushr TIME_BITS
                if (i > 0 && a[i-1] ushr TIME_BITS == key || i < a.lastIndex && a[i+1] ushr TIME_BITS == key) continue
                val wanted = key + jitter
                while (j < b.size && (b[j] ushr TIME_BITS) < wanted) j++
                if (j == b.size) break
                if (b[j] ushr TIME_BITS != wanted || j < b.lastIndex && b[j+1] ushr TIME_BITS == wanted) continue
                val frame = a[i].toInt() and TIME_MASK
                val lag = (b[j].toInt() and TIME_MASK) - frame
                if (abs(lag) > range || minOf(n, m - lag) - maxOf(0, -lag) < MIN_FRAMES) continue
                // One loud attack paired with many targets still supplies at most one time anchor.
                val id = (lag + range) * n + frame
                votes[id] = minOf(4, (votes[id] ?: 0) + if (jitter == 0) 2 else 1)
            }
        }
        if (votes.size < 8) return null
        val hist = IntArray(2 * range + 1)
        for ((id, weight) in votes) hist[id / n] += weight
        val peak = bestBin(hist)
        val score = support(hist, peak)
        if (score < 20) return null
        var other = 0
        for (i in hist.indices) if (abs(i - peak) > 3) other = maxOf(other, support(hist, i))
        val margin = 1.0 - other.toDouble() / score
        if (margin < 0.30) return null

        val lag = peak - range
        val start = maxOf(0, -lag)
        val end = minOf(n, m - lag)
        val thirds = Array(3) { IntArray(hist.size) }
        val blocks = BooleanArray(8)
        val anchors = BooleanArray(n)
        var weightedLag = 0L
        for ((id, weight) in votes) {
            val f = id % n
            val bin = id / n
            if (abs(bin - peak) <= 1) weightedLag += (bin - range).toLong() * weight
            if (f !in start until end) continue
            thirds[(f - start) * thirds.size / (end - start)][bin] += weight
            if (abs(bin - peak) > 1) continue
            anchors[f] = true
            blocks[(f - start) * blocks.size / (end - start)] = true
        }
        // A denser section must not overrule an edit or a changing clock elsewhere in the clip.
        var low = peak
        var high = peak
        for (local in thirds) {
            val best = bestBin(local)
            if (support(local, best) < 12) continue
            low = minOf(low, best)
            high = maxOf(high, best)
            if (high - low > 2) return null
        }
        val count = anchors.count { it }
        val span = anchors.indexOfLast { it } - anchors.indexOfFirst { it }
        val coverage = blocks.count { it }.toDouble() / blocks.size
        if (count < 8 || coverage < 0.5 || span < (end - start) / 2) return null
        // A shared jingle plus a stray hash elsewhere is not evidence spanning the scene.
        // Require independent timing anchors on both sides, not just the two most distant hits.
        val third = (end - start) / 3
        val quorum = maxOf(2, count / 12)
        if ((start until start + third).count { anchors[it] } < quorum ||
            (end - third until end).count { anchors[it] } < quorum) return null
        val density = (count * 25.0 / (end - start)).coerceAtMost(1.0)
        val confidence = 0.40 * margin + 0.35 * coverage + 0.25 * density
        if (confidence < 0.60) return null
        val offset = (weightedLag * STEP_MS.toDouble() / score).roundToLong()
        return Match(offset, confidence, count, span * STEP_MS, margin, coverage)
    }

    private fun support(hist: IntArray, i: Int) =
        hist[i] + hist.getOrElse(i - 1) { 0 } + hist.getOrElse(i + 1) { 0 }

    private fun bestBin(hist: IntArray): Int {
        var best = 0
        for (i in hist.indices) {
            val delta = support(hist, i) - support(hist, best)
            if (delta > 0 || delta == 0 && hist[i] > hist[best]) best = i
        }
        return best
    }

    private data class Peak(val frame: Int, val bin: Int)

    // A loop whose period is not a multiple of the hop may produce apparently unique pair hashes.
    // Look for the same spectral peaks recurring across most of the overlap, allowing ±1 frame.
    private fun periodic(peaks: List<Peak>, frames: Int): Boolean {
        val repeats = IntArray(frames / 2 + 2)
        for (sameBin in peaks.groupBy { it.bin }.values) {
            for (i in sameBin.indices) for (j in i + 1 until sameBin.size) {
                val lag = sameBin[j].frame - sameBin[i].frame
                if (lag >= repeats.size) break
                repeats[lag]++
            }
        }
        fun recurring(lag: Int, fraction: Double, minimum: Int): Boolean {
            val overlap = peaks.size * (frames - lag).toDouble() / frames
            return support(repeats, lag) >= maxOf(minimum.toDouble(), overlap * fraction)
        }
        for (i in 8..frames / 2) {
            if (recurring(i, 0.60, 8)) return true
            // Speech can hide a loop's repetitions. Require a second multiple before vetoing it.
            if (i >= 20 && i * 2 <= frames / 2 && recurring(i, 0.15, 12) && recurring(i * 2, 0.15, 12)) return true
        }
        return false
    }

    private fun fingerprints(pcm: FloatArray, frames: Int): LongArray {
        val bands = edges.size - 1
        val power = DoubleArray(frames * bands)
        val bins = IntArray(power.size)
        val x = DoubleArray(FFT)
        val y = DoubleArray(FFT)
        // Narrow bands separate the dub's harmonics from quieter backing music. Keep only
        // peaks with five times the mean power of their band, not the broad noise floor.
        fun takePeaks(f: Int, spectrum: DoubleArray) {
            for (band in 0 until bands) {
                val from = edges[band]
                val to = edges[band + 1]
                var bin = from
                var sum = 0.0
                for (k in from until to) {
                    if (spectrum[k] > spectrum[bin]) bin = k
                    sum += spectrum[k]
                }
                val p = spectrum[bin]
                if (!p.isFinite() || p < 1e-4 || p * (to - from) < 5.0 * sum ||
                    p <= spectrum[bin - 1] || p <= spectrum[bin + 1]) continue
                power[f * bands + band] = p
                bins[f * bands + band] = bin
            }
        }
        val last = (frames * HOP - FFT) / HOP
        for (f in 0..last step 2) {
            spectra(pcm, f * HOP, minOf(f + 1, last) * HOP, x, y)
            takePeaks(f, x)
            if (f < last) takePeaks(f + 1, y)
        }
        val peaks = ArrayList<Peak>()
        for (f in 3 until frames - 6) for (band in 0 until bands) {
            val id = f * bands + band
            val p = power[id]
            if (p <= 0.0) continue
            if ((1..3).any { power[id - it * bands] >= p || power[id + it * bands] > p }) continue
            if (minOf(power[id - 3 * bands], power[id + 3 * bands]) > p * 0.92) continue
            peaks.add(Peak(f, bins[id]))
        }

        if (peaks.size < 8 || periodic(peaks, frames)) return LongArray(0)
        // Sorted primitive keys avoid an object per pair. Delta [6,65] leaves space for +/-1 jitter.
        val hashes = LongArray(peaks.size * FAN_OUT)
        var size = 0
        for (i in peaks.indices) {
            val a = peaks[i]
            var left = FAN_OUT
            for (j in i + 1 until peaks.size) {
                val b = peaks[j]
                val dt = b.frame - a.frame
                if (dt > 65) break
                if (dt < 6 || abs(a.bin - b.bin) < 2) continue
                val key = (a.bin shl 16) or (b.bin shl 8) or dt
                hashes[size++] = (key.toLong() shl TIME_BITS) or a.frame.toLong()
                if (--left == 0) break
            }
        }
        return hashes.copyOf(size).apply { sort() }
    }

    /** Two real Hann windows share a single complex FFT. Mirror bins separate the spectra. */
    private fun spectra(pcm: FloatArray, first: Int, second: Int, x: DoubleArray, y: DoubleArray) {
        for (i in 0 until FFT) {
            x[reverse[i]] = pcm[first + i] * window[i]
            y[reverse[i]] = pcm[second + i] * window[i]
        }
        var half = 1
        while (half < FFT) {
            val stride = FFT / (2 * half)
            for (base in 0 until FFT step (2 * half)) {
                for (j in 0 until half) {
                    val i = base + j
                    val k = i + half
                    val c = cosine[j * stride]
                    val s = sine[j * stride]
                    val re = x[k] * c - y[k] * s
                    val im = x[k] * s + y[k] * c
                    x[k] = x[i] - re
                    y[k] = y[i] - im
                    x[i] += re
                    y[i] += im
                }
            }
            half *= 2
        }
        // Only positive frequencies below Nyquist are needed, so mirror bins stay untouched.
        for (k in 1..edges.last()) {
            val reA = x[k] + x[FFT - k]
            val imA = y[k] - y[FFT - k]
            val reB = y[k] + y[FFT - k]
            val imB = x[FFT - k] - x[k]
            x[k] = (reA * reA + imA * imA) * 0.25
            y[k] = (reB * reB + imB * imB) * 0.25
        }
    }
}
