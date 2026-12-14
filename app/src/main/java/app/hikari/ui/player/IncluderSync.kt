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

    data class Scene(val label: String, val startMs: Long)
    data class Match(val scene: Scene, val offsetMs: Long)

    fun scenes(position: Long, duration: Long, chapters: List<TimeStamp>): List<Scene> = buildList {
        val last = if (duration > 0) (duration - WINDOW_MS).coerceAtLeast(0) else Long.MAX_VALUE
        fun addScene(label: String, start: Long) {
            val actual = start.coerceIn(0, last)
            if (none { abs(it.startMs - actual) < WINDOW_MS * 2 / 3 }) add(Scene(label, actual))
        }
        fun middle(type: ChapterType): Long? = chapters.firstOrNull {
            it.type == type && it.start.isFinite() && it.end.isFinite() && it.start >= 0 &&
                it.end - it.start >= 6 && (duration <= 0 || it.end * 1000 <= duration + 1000)
        }?.let { ((it.start + it.end) * 500).toLong() - WINDOW_MS / 2 }

        addScene("Текущая сцена", position - WINDOW_MS / 3)
        val ending = middle(ChapterType.Ending)
        val opening = middle(ChapterType.Opening) ?: middle(ChapterType.MixedOp)
        if (ending != null) addScene("Эндинг", ending)
        else if (duration > 0) addScene("Конец серии", duration - minOf(65_000, duration / 4))
        if (opening != null) addScene("Опенинг", opening)
        else addScene("Начало серии", if (duration > 0) minOf(48_000, duration / 6) else 0)
        if (duration > 0) addScene("Середина серии", duration / 2 - WINDOW_MS / 2)
    }

    suspend fun findMatch(
        scenes: List<Scene>,
        progress: (Scene, Int) -> Unit,
        failed: (Scene, Exception?) -> Unit,
        samples: suspend (startMs: Long, dub: Boolean) -> FloatArray,
    ): Match? {
        for ((index, scene) in scenes.withIndex()) {
            progress(scene, index)
            try {
                // Each slow source gets a limit. A failed seek at the end must not block the opening.
                val pair = withTimeoutOrNull(18_000) {
                    val reference = samples(scene.startMs, false)
                    if (reference.size < MIN_OVERLAP * FRAME) reference to FloatArray(0)
                    else reference to samples(scene.startMs, true)
                }
                if (pair == null || minOf(pair.first.size, pair.second.size) < MIN_OVERLAP * FRAME) {
                    failed(scene, null)
                    continue
                }
                val shift = withContext(Dispatchers.Default) { offsetMs(pair.first, pair.second) }
                if (shift != null) return Match(scene, shift)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(scene, e)
            }
        }
        return null
    }

    // Positive changes in log energy. Separate low and high frequencies so speech does not mask effects.
    private fun attacks(pcm: FloatArray): Array<DoubleArray> {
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
        return bands
    }

    fun offsetMs(reference: FloatArray, dub: FloatArray): Long? {
        val n = minOf(reference.size, dub.size) / FRAME
        if (n < MIN_OVERLAP) return null
        val a = attacks(reference)
        val b = attacks(dub)
        val range = minOf(RANGE, n - MIN_OVERLAP)
        fun score(lag: Int, part: Int = -1): Double {
            val from = maxOf(-lag, 0)
            val length = n - abs(lag)
            val start = if (part < 0) from else from + length * part / 3
            val end = if (part < 0) from + length else from + length * (part + 1) / 3
            var total = 0.0
            for (k in a.indices) {
                var sx = 0.0; var sy = 0.0; var xx = 0.0; var yy = 0.0; var xy = 0.0
                for (i in start until end) {
                    val x = a[k][i]
                    val y = b[k][i + lag]
                    sx += x; sy += y; xx += x*x; yy += y*y; xy += x*y
                }
                val count = (end - start).toDouble()
                val vx = xx - sx*sx/count
                val vy = yy - sy*sy/count
                if (vx > 1.0 && vy > 1.0) total += (xy - sx*sy/count) / sqrt(vx*vy)
            }
            return total / a.size
        }
        val scores = DoubleArray(2 * range + 1) { score(it - range) }
        val best = scores.indices.maxBy { scores[it] }
        val other = scores.indices.filter { abs(it - best) > 8 }.maxOfOrNull { scores[it] } ?: 0.0
        if (scores[best] < 0.23 || scores[best] - other < 0.075) return null
        val lag = best - range
        if ((0..2).count { score(lag, it) >= 0.17 } < 2) return null
        return lag * 10L
    }
}
