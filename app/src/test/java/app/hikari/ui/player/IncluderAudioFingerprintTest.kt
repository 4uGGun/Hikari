package app.hikari.ui.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class IncluderAudioFingerprintTest {
    private val rate = IncluderAudioFingerprint.SAMPLE_RATE

    // Synthetic music and percussion at irregular times, deliberately unrelated to the speech.
    private fun soundtrack(seed: Int, seconds: Int = 9): FloatArray {
        val rng = Random(seed)
        val out = FloatArray(seconds * rate)
        repeat(seconds * 19) {
            val start = rng.nextInt(out.size - 3200)
            val freq = rng.nextDouble(360.0, 6200.0)
            val strength = rng.nextDouble(0.06, 0.19)
            repeat(3200) { t ->
                val amplitude = strength * (1.0 - t / 3200.0)
                val wave = sin(2 * PI * t * freq / rate) + (rng.nextFloat() - 0.5) * 0.25
                out[start + t] += (amplitude * wave).toFloat()
            }
        }
        return out
    }

    private fun voice(seed: Int, size: Int): FloatArray {
        val rng = Random(seed)
        val out = FloatArray(size)
        var at = 0
        while (at < size) {
            val freq = rng.nextDouble(90.0, 260.0)
            val len = rng.nextInt(1300, 4100)
            for (i in 0 until minOf(len, size - at)) {
                val p = 2 * PI * freq * i / rate
                out[at + i] = (sin(PI * i / len) * (sin(p) + 0.5 * sin(2 * p) + 0.3 * sin(4 * p))).toFloat()
            }
            at += len + rng.nextInt(500)
        }
        return out
    }

    private fun shift(source: FloatArray, offset: Int) =
        FloatArray(source.size) { source.getOrNull(it - offset * 16) ?: 0f }

    @Test fun findsTheSharedMusicUnderDifferentLouderVoicesInBothDirections() {
        val shared = soundtrack(7)
        val a = voice(8, shared.size)
        val b = voice(9, shared.size)
        val ref = FloatArray(a.size) { 0.8f * shared[it] + 0.32f * a[it] }
        for (lag in listOf(-1547, 0, 885, 2063)) {
            val music = shift(shared, lag)
            val dub = FloatArray(b.size) { 0.55f * music[it] + 0.42f * b[it] }
            val hit = requireNotNull(IncluderAudioFingerprint.match(ref, dub)) { "No offset for " + lag }
            assertTrue(hit.toString(), abs(hit.offsetMs - lag) <= 10)
            assertTrue(hit.margin in 0.30..1.0 && hit.confidence in 0.60..1.0)
            assertTrue(hit.anchors >= 8 && hit.coverage in 0.50..1.0 && hit.coverageMs >= 3000)
        }
    }

    @Test fun rejectsSilenceUnrelatedVoicesLoopsAndInsufficientEvidence() {
        val a = soundtrack(11)
        val beat = FloatArray(a.size) { a[it % (rate / 2)] }
        val offGridBeat = FloatArray(a.size) { a[it % (rate / 2 + 57)] }
        assertNull(IncluderAudioFingerprint.match(a, FloatArray(a.size)))
        assertNull(IncluderAudioFingerprint.match(voice(12, a.size), voice(13, a.size)))
        assertNull(IncluderAudioFingerprint.match(a, soundtrack(14)))
        assertNull(IncluderAudioFingerprint.match(beat, beat))
        assertNull(IncluderAudioFingerprint.match(offGridBeat, offGridBeat))
        assertNull(IncluderAudioFingerprint.match(a, a.copyOf(rate)))
        assertNull(IncluderAudioFingerprint.match(a, shift(a, 2000), maxOffsetMs = 1000))
        val oneHit = a.copyOf().apply { fill(0f, rate) }
        assertNull(IncluderAudioFingerprint.match(oneHit, oneHit))
    }

    @Test fun conflictingCutsAndChangingClocksAreNotOneDelay() {
        val source = soundtrack(22)
        val edited = FloatArray(source.size) { i -> source[if (i < source.size * 2 / 3) i else i - 250 * 16] }
        val drift = FloatArray(source.size) { i -> source[i - (0.012 * i).toInt()] }
        assertNull(IncluderAudioFingerprint.match(source, edited))
        assertNull(IncluderAudioFingerprint.match(source, drift))
    }

    @Test fun aSmallDriftBetweenTheOuterThirdsStillVetoesAConstantDelay() {
        val source = soundtrack(101)
        val drift = FloatArray(source.size) { i -> source[i - (0.007 * i).toInt()] }
        assertNull(IncluderAudioFingerprint.match(source, drift))
    }

    @Test fun aShortExcerptSurvivesGainNoiseAndOffGridDelay() {
        val source = soundtrack(41, seconds = 5)
        val shifted = shift(source, -577)
        val rng = Random(42)
        val dub = FloatArray(source.size) { 0.45f * shifted[it] + (rng.nextFloat() - 0.5f) * 0.005f }
        val hit = requireNotNull(IncluderAudioFingerprint.match(source, dub))
        assertTrue(hit.toString(), abs(hit.offsetMs + 577) <= 10)
    }
}
