package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** 16 kHz mono. Positive means the same event is later in the dub, so seek the dub ahead. */
internal object IncluderSync {
    const val WINDOW_MS = 18_000L
    private const val FRAME = 160 // 10 ms
    private const val RANGE = 800 // ±8 seconds
    private const val MIN_OVERLAP = 600
    private const val MIN_SAMPLES = MIN_OVERLAP * FRAME
    private const val AGREEMENT_MS = 30L
    private const val PARTS = 3

    data class Scene(
        val label: String,
        val startMs: Long,
        val aniSkipOpening: Boolean = false,
        val isOpening: Boolean = aniSkipOpening,
    )
    data class Match(val scene: Scene, val offsetMs: Long)

    fun scenes(
        position: Long,
        duration: Long,
        chapters: List<TimeStamp>,
        aniSkip: List<TimeStamp> = emptyList(),
    ): List<Scene> = buildList {
        val last = if (duration > 0) (duration - WINDOW_MS).coerceAtLeast(0) else Long.MAX_VALUE
        fun addScene(label: String, start: Long) {
            val actual = start.coerceIn(0, last)
            if (none { abs(it.startMs - actual) < WINDOW_MS * 2 / 3 }) add(Scene(label, actual))
        }
        fun middle(type: ChapterType): Long? = chapters.firstOrNull {
            it.type == type && it.start.isFinite() && it.end.isFinite() && it.start >= 0 &&
                it.end - it.start >= 6 && (duration <= 0 || it.end * 1000 <= duration + 1000)
        }?.let { ((it.start + it.end) * 500).toLong() - WINDOW_MS / 2 }

        // Only the current picture's AniSkip OP, never a source's title, mixed OP or the other dub's marks.
        val op = aniSkip.firstOrNull {
            it.type == ChapterType.Opening && it.start.isFinite() && it.end.isFinite() &&
                it.start >= 0 && (it.end - it.start) * 1000 >= WINDOW_MS && it.end * 1000 <= duration
        }
        if (op != null) add(Scene("Опенинг AniSkip", ((op.start + op.end) * 500).toLong() - WINDOW_MS / 2, true))
        addScene("Текущая сцена", position - WINDOW_MS / 3)
        val ending = middle(ChapterType.Ending)
        if (ending != null) addScene("Эндинг", ending)
        else if (duration > 0) addScene("Конец серии", duration - minOf(65_000, duration / 4))
        if (op == null) {
            val opening = middle(ChapterType.Opening) ?: middle(ChapterType.MixedOp)
            if (opening != null) addScene("Опенинг", opening)
            else addScene("Начало серии", if (duration > 0) minOf(48_000, duration / 6) else 0)
        }
        if (duration > 0) addScene("Середина серии", duration / 2 - WINDOW_MS / 2)
    }

    /** A contradictory window suggests an edit or a different clock, not a single correctable delay. */
    internal sealed interface Evidence {
        data object Conflict : Evidence
        data class Aligned(val offset: Long, val strong: Boolean, val uniqueOpening: Boolean) : Evidence
    }

    suspend fun findMatch(
        scenes: List<Scene>,
        progress: (Scene, Int) -> Unit,
        failed: (Scene, Exception?) -> Unit,
        samples: suspend (startMs: Long, dub: Boolean) -> FloatArray,
    ): Match? {
        var first: Match? = null
        for ((index, scene) in scenes.withIndex()) {
            progress(scene, index)
            try {
                // One decoder at a time. Four attempts fit inside the player's overall 55 s limit.
                val pair = withTimeoutOrNull(12_000) {
                    val reference = samples(scene.startMs, false)
                    if (reference.size < MIN_SAMPLES) return@withTimeoutOrNull null
                    if (reference.none { abs(it) > 0.0001f }) return@withTimeoutOrNull reference to null
                    val dub = samples(scene.startMs, true)
                    if (dub.size < MIN_SAMPLES) return@withTimeoutOrNull null
                    reference to dub
                }
                if (pair == null) {
                    failed(scene, null)
                    continue
                }
                val dub = pair.second ?: continue // No second read for a silent reference.
                val evidence = withContext(Dispatchers.Default) { analyse(pair.first, dub) } ?: continue
                if (evidence !is Evidence.Aligned) {
                    if (scene.aniSkipOpening) continue // A cut OP must not block two independent fallback scenes.
                    return null
                }
                val match = Match(scene, evidence.offset)
                // Different spoken dubs may share only the opening song. Weak matches still need another scene.
                if (scene.aniSkipOpening && evidence.uniqueOpening && first == null) return match
                if (scenes.size == 1) return match.takeIf { !scene.aniSkipOpening && evidence.strong }
                val previous = first
                if (previous != null) {
                    // Prefer the scene closest to playback. A conflicting cut vetoes even a strong peak.
                    if (abs(previous.offsetMs - match.offsetMs) > AGREEMENT_MS) return null
                    return if (previous.scene.aniSkipOpening) match else previous
                }
                first = match
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(scene, e)
            }
        }
        // No trusted anchor or second agreeing scene.
        return null
    }

    /** Prefix sums let the global and three local Pearson scores share a single dot product pass. */
    private class Band(val values: DoubleArray) {
        private val sums = DoubleArray(values.size + 1)
        private val squares = DoubleArray(values.size + 1)

        init {
            for (i in values.indices) {
                sums[i + 1] = sums[i] + values[i]
                squares[i + 1] = squares[i] + values[i] * values[i]
            }
        }

        fun correlation(b: Band, start: Int, end: Int, lag: Int, xy: Double): Double {
            val n = (end - start).toDouble()
            val x = sums[end] - sums[start]
            val y = b.sums[end + lag] - b.sums[start + lag]
            val vx = squares[end] - squares[start] - x * x / n
            val vy = b.squares[end + lag] - b.squares[start + lag] - y * y / n
            return if (vx > 1.0 && vy > 1.0) (xy - x * y / n) / sqrt(vx * vy) else 0.0
        }
    }

    // Positive changes in log energy. Separate low and high frequencies so speech does not mask effects.
    private fun attacks(pcm: FloatArray): Array<Band> {
        val frames = pcm.size / FRAME
        val bands = Array(3) { DoubleArray(frames) }
        var low = 0.0
        var mid = 0.0
        for (i in 0 until frames) {
            for (j in i * FRAME until (i + 1) * FRAME) {
                val x = pcm[j].toDouble()
                low += 0.07 * (x - low)
                mid += 0.55 * (x - mid)
                bands[0][i] += low * low
                bands[1][i] += (mid - low) * (mid - low)
                bands[2][i] += (x - mid) * (x - mid)
            }
        }
        for (band in bands) {
            for (i in band.indices) band[i] = ln(0.00001 + band[i])
            for (i in band.indices.reversed()) {
                band[i] = if (i < 3) 0.0 else (band[i] - (band[i-1] + band[i-2] + band[i-3]) / 3).coerceIn(0.0, 3.0)
            }
        }
        return Array(bands.size) { Band(bands[it]) }
    }

    private data class Peak(val index: Int, val score: Double, val margin: Double) {
        // For a one-scene decision, even a competing peak just 30–80 ms away is ambiguous.
        fun isolated(scores: DoubleArray, gap: Double) =
            scores.indices.none { abs(it - index) > 2 && score - scores[it] < gap }
    }

    private fun peak(scores: DoubleArray): Peak {
        var best = 0
        for (i in scores.indices) if (scores[i] > scores[best]) best = i
        var other = 0.0
        for (i in scores.indices) if (abs(i - best) > 8) other = maxOf(other, scores[i])
        return Peak(best, scores[best], scores[best] - other)
    }

    fun offsetMs(reference: FloatArray, dub: FloatArray): Long? =
        (analyse(reference, dub) as? Evidence.Aligned)?.offset

    internal fun analyse(reference: FloatArray, dub: FloatArray): Evidence? {
        val n = minOf(reference.size, dub.size) / FRAME
        if (n < MIN_OVERLAP) return null
        val a = attacks(reference)
        val b = attacks(dub)
        val range = minOf(RANGE, n - MIN_OVERLAP)
        val scores = DoubleArray(2 * range + 1)
        val parts = Array(PARTS) { DoubleArray(scores.size) }
        for (lag in -range..range) {
            val index = lag + range
            val from = maxOf(-lag, 0)
            val length = n - abs(lag)
            for (k in a.indices) {
                val x = a[k].values
                val y = b[k].values
                var total = 0.0
                var start = from
                for (p in parts.indices) {
                    val end = from + length * (p + 1) / PARTS
                    var xy = 0.0
                    for (i in start until end) xy += x[i] * y[i + lag]
                    parts[p][index] += a[k].correlation(b[k], start, end, lag, xy) / a.size
                    total += xy
                    start = end
                }
                scores[index] += a[k].correlation(b[k], from, from + length, lag, total) / a.size
            }
        }
        val best = peak(scores)
        if (best.score < 0.23 || best.margin < 0.075) return null
        // Search each third independently, rather than only testing the single global lag.
        // Two agreeing thirds suffice through dialogue; a confident conflicting third vetoes it.
        // A broad peak may support an exact lag, but cannot be the only decisive evidence.
        val local = parts.map(::peak).filter { it.score >= 0.20 && (it.margin >= 0.055 || it.index == best.index) }
        if (local.size < 2 || local.none { it.margin >= 0.055 }) return null
        val low = minOf(best.index, local.minOf { it.index })
        val high = maxOf(best.index, local.maxOf { it.index })
        if ((high - low) * 10L > AGREEMENT_MS) return Evidence.Conflict
        val strong = local.size == PARTS && local.all { it.margin >= 0.055 } && best.score >= 0.40 && best.margin >= 0.14
        val lag = best.index - range
        // At least three seconds per third, all within one frame. Reject a clipped search peak.
        val uniqueOpening = strong && abs(lag) < range && n - abs(lag) >= 300 * PARTS &&
            high - low <= 1 && best.score >= 0.50 && best.isolated(scores, 0.18) &&
            local.indices.all { local[it].score >= 0.35 && local[it].isolated(parts[it], 0.10) }
        return Evidence.Aligned(lag * 10L, strong, uniqueOpening)
    }
}
