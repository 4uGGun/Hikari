package app.hikari.ui.player

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class IncluderSyncTest {
    private fun scene(seed: Int): FloatArray {
        val rng = Random(seed)
        val samples = FloatArray(18 * 16000)
        repeat(105) {
            val start = rng.nextInt(samples.size - 3200)
            val strength = rng.nextFloat() * 0.7f
            repeat(3200) { i -> samples[start+i] += strength * (rng.nextFloat() - 0.5f) * (1 - i/3200f) }
        }
        return samples
    }

    @Test fun matchesDifferentVoiceOversAndGainsInBothDirections() {
        val effects = scene(1)
        val voiceA = scene(2)
        val voiceB = scene(3)
        val ref = FloatArray(effects.size) { effects[it] + voiceA[it] * 0.4f }
        for (shift in listOf(1530L, -2360L, 0L, 7250L)) {
            val other = FloatArray(ref.size) { i ->
                val original = effects.getOrNull(i - shift.toInt()*16) ?: 0f
                (original + voiceB[i] * 0.4f) * 0.6f
            }
            assertEquals(shift, IncluderSync.offsetMs(ref, other))
        }
    }

    @Test fun skipsSilenceUnrelatedScenesAndRepetitiveBeats() {
        val a = scene(90)
        assertNull(IncluderSync.offsetMs(a, FloatArray(a.size)))
        assertNull(IncluderSync.offsetMs(a, scene(91)))
        val beat = FloatArray(a.size) { a[it % 8000] }
        assertNull(IncluderSync.offsetMs(beat, beat))
        assertNull(IncluderSync.offsetMs(a, a.copyOf(16000)))
    }
}
