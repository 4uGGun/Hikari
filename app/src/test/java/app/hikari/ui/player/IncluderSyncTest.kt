package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.delay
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
        for (shift in listOf(1530L, -2360L, 0L, 7250L, 4040L, -4040L)) {
            val other = FloatArray(ref.size) { i ->
                val original = effects.getOrNull(i - shift.toInt()*16) ?: 0f
                (original + voiceB[i] * 0.4f) * 0.6f
            }
            assertEquals(shift, IncluderSync.offsetMs(ref, other))
        }
    }

    @Test fun findsEndingAfterSilentDialogueAndStopsReading() = runBlocking {
        val marks = listOf(TimeStamp(1350.0, 1440.0, "ED", ChapterType.Ending),
            TimeStamp(80.0, 170.0, "OP", ChapterType.Opening))
        val scenes = IncluderSync.scenes(380_000, 1440_000, marks)
        assertEquals(listOf(374_000L, 1386_000L, 116_000L, 711_000L), scenes.map { it.startMs })
        val music = scene(15)
        val visited = mutableListOf<String>()
        val result = IncluderSync.findMatch(scenes, { s, _ -> visited.add(s.label) }, { _, _ -> fail() }) { start, dub ->
            when {
                start != 1386_000L -> FloatArray(music.size)
                !dub -> music
                else -> FloatArray(music.size) { music.getOrNull(it - 4040 * 16) ?: 0f }
            }
        }
        assertEquals(listOf("Текущая сцена", "Эндинг"), visited)
        assertEquals(4040L, result?.offsetMs)
    }

    @Test fun skipsSlowOrUnavailableScenesAndFindsOpening() = runTest {
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList())
        var failures = 0
        val result = IncluderSync.findMatch(scenes, { _, _ -> }, { _, _ -> failures++ }) { start, _ ->
            if (start == scenes[0].startMs) delay(40_000)
            if (start == scenes[1].startMs) error("unavailable")
            scene(4)
        }
        assertEquals(2, failures)
        assertEquals(48_000L, result?.scene?.startMs)
        assertEquals(0L, result?.offsetMs)
    }

    @Test fun avoidsDuplicateWindowsAndBoundsUnknownOrShortEpisodes() {
        assertEquals(listOf(0L), IncluderSync.scenes(9000, 12500, emptyList()).map { it.startMs })
        assertEquals(listOf(144_000L, 0L), IncluderSync.scenes(150_000, -1, emptyList()).map { it.startMs })
        assertEquals(3, IncluderSync.scenes(54_000, 1440_000, emptyList()).size)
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
