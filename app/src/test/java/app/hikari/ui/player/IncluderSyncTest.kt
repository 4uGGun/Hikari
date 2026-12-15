package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.CancellationException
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

    private val op = TimeStamp(80.0, 170.0, "music", ChapterType.Opening)

    @Test fun onlyACompleteVerifiedAniSkipOpeningGoesFirstAndNeverTwice() {
        val near = IncluderSync.scenes(122_000, 1440_000, listOf(op), aniSkip = listOf(op))
        assertEquals(116_000L, near.first().startMs)
        assertTrue(near.first().aniSkipOpening)
        assertEquals(1, near.count { it.startMs == 116_000L })
        val untrusted = listOf(
            op.copy(type = ChapterType.Ending), op.copy(type = ChapterType.MixedOp),
            op.copy(type = ChapterType.Other, name = "Опенинг AniSkip"), op.copy(start = Double.NaN),
            op.copy(start = -1.0), op.copy(end = Double.POSITIVE_INFINITY),
            op.copy(end = 97.99), op.copy(end = 1441.0),
        )
        val normal = IncluderSync.scenes(380_000, 1440_000, listOf(op), aniSkip = untrusted)
        assertFalse(normal.any { it.aniSkipOpening })
        assertEquals(374_000L, normal.first().startMs)
        assertFalse(IncluderSync.scenes(380_000, -1, emptyList(), listOf(op)).any { it.aniSkipOpening })
    }

    @Test fun trustedSongAloneCanSetTheDelayInEitherDirectionWithOnlyTwoReads() = runBlocking {
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList(), aniSkip = listOf(op))
        assertEquals(listOf(116_000L, 374_000L, 1375_000L, 711_000L), scenes.map { it.startMs })
        val music = scene(211)
        for (lag in listOf(-2360, 0, 4040, 7250)) {
            val reads = mutableListOf<Boolean>()
            val match = IncluderSync.findMatch(scenes, { _, i -> assertEquals(0, i) }, { _, _ -> fail() }) { start, dub ->
                assertEquals(116_000L, start)
                reads.add(dub)
                if (dub) shifted(music, lag).also { x -> for (i in x.indices) x[i] *= 0.6f } else music
            }
            assertEquals(listOf(false, true), reads)
            assertEquals(lag.toLong(), match?.offsetMs)
            assertTrue(match?.scene?.aniSkipOpening == true)
        }
    }

    @Test fun sameNamedSourceOpeningIsNotAnAniSkipAnchor() = runBlocking {
        val marks = listOf(op.copy(name = "Опенинг AniSkip"))
        val scenes = IncluderSync.scenes(380_000, 1440_000, marks)
        val music = scene(60)
        val silence = FloatArray(music.size)
        val match = IncluderSync.findMatch(scenes, { _, _ -> }, { _, _ -> fail() }) { start, _ ->
            if (start == 116_000L) music else silence
        }
        assertNull(match)
    }

    @Test fun rejectsRepeatedMissingOrEditedMusicAndAClippedPeakAsTheOnlyEvidence() = runBlocking {
        val anchor = IncluderSync.scenes(380_000, 1440_000, emptyList(), listOf(op)).first()
        val music = scene(62)
        val beat = FloatArray(music.size) { music[it % 8000] }
        val cut = FloatArray(music.size) { i -> music[if (i < music.size * 2 / 3) i else i - 400 * 16] }
        val partial = music.copyOf().apply { fill(0f, size * 2 / 3) }
        for ((a, b) in listOf(beat to beat, music to scene(63), music to cut, music to partial,
            music to shifted(music, 8000))) {
            val match = IncluderSync.findMatch(listOf(anchor), { _, _ -> }, { _, _ -> fail() }) { _, dub ->
                if (dub) b else a
            }
            assertNull(match)
        }
    }

    @Test fun missingOpeningFallsBackToTwoIndependentMatchingScenes() = runBlocking {
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList(), listOf(op))
        val current = scene(80)
        val later = scene(82)
        suspend fun tryFallback(agrees: Boolean): IncluderSync.Match? =
            IncluderSync.findMatch(scenes, { _, _ -> }, { _, _ -> fail() }) { start, dub ->
                val now = start == scenes[1].startMs
                val reference = if (now) current else later
                when {
                    start == 116_000L -> if (dub) scene(85) else scene(84)
                    !dub -> reference
                    else -> shifted(reference, if (now || agrees) -330 else 210)
                }
            }
        assertEquals(-330L, tryFallback(true)?.offsetMs)
        assertNull(tryFallback(false))
    }

    @Test fun confirmsMusicInTwoScenesAndSkipsTheDubReadForSilence() = runBlocking {
        val marks = listOf(TimeStamp(1350.0, 1440.0, "ED", ChapterType.Ending),
            TimeStamp(80.0, 170.0, "OP", ChapterType.Opening))
        val scenes = IncluderSync.scenes(380_000, 1440_000, marks)
        assertEquals(listOf(374_000L, 1386_000L, 116_000L, 711_000L), scenes.map { it.startMs })
        val ending = scene(15)
        val opening = scene(16)
        var reads = 0
        val visited = mutableListOf<String>()
        val result = IncluderSync.findMatch(scenes, { s, _ -> visited.add(s.label) }, { _, _ -> fail() }) { start, dub ->
            reads++
            val music = if (start == 1386_000L) ending else opening
            when {
                start == 374_000L -> FloatArray(music.size)
                !dub -> music
                else -> shifted(music, 4040)
            }
        }
        assertEquals(listOf("Текущая сцена", "Эндинг", "Опенинг"), visited)
        assertEquals(5, reads)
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

    private fun shifted(input: FloatArray, ms: Int) =
        FloatArray(input.size) { input.getOrNull(it - ms * 16) ?: 0f }

    @Test fun rejectsAnEditOrDriftWithinOneScene() {
        val reference = scene(50)
        val cut = FloatArray(reference.size) { i ->
            reference[if (i < reference.size * 2 / 3) i else i - 400 * 16]
        }
        val drift = FloatArray(reference.size) { i ->
            reference[i - (90.0 * 16 * i / reference.size).toInt()]
        }
        assertNull(IncluderSync.offsetMs(reference, cut))
        assertNull(IncluderSync.offsetMs(reference, drift))
    }

    @Test fun closeOffsetsPreferCurrentSceneAndDoNotReadMoreWindows() = runBlocking {
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList())
        val first = scene(18)
        val last = scene(19)
        var reads = 0
        val match = IncluderSync.findMatch(scenes, { _, _ -> }, { _, _ -> fail() }) { start, dub ->
            reads++
            val current = start == scenes.first().startMs
            val reference = if (current) first else last
            if (dub) shifted(reference, if (current) -770 else -760) else reference
        }
        assertEquals(-770L, match?.offsetMs)
        assertEquals(4, reads)
    }

    @Test fun cancellationDoesNotAdvanceToTheNextWindow() = runBlocking {
        val cancel = CancellationException("changed episode")
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList())
        val thrown = runCatching {
            IncluderSync.findMatch(scenes, { _, i -> assertEquals(0, i) }, { _, _ -> fail() }) { _, _ -> throw cancel }
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
    }

    @Test fun conflictingOffsetsAcrossScenesCannotProduceOneShift() = runBlocking {
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList())
        val current = scene(12)
        val ending = scene(13)
        var visited = 0
        val result = IncluderSync.findMatch(scenes, { _, _ -> visited++ }, { _, _ -> fail() }) { start, dub ->
            val atCurrent = start == scenes.first().startMs
            val reference = if (atCurrent) current else ending
            if (dub) shifted(reference, if (atCurrent) 200 else 360) else reference
        }
        assertNull(result)
        assertEquals(2, visited)
    }

    @Test fun aShortClipNeedsStrongLocalAgreementAndAnIsolatedOpeningIsNotEnough() = runBlocking {
        val music = scene(21)
        val scenes = IncluderSync.scenes(380_000, 1440_000, emptyList())
        suspend fun match(windows: List<IncluderSync.Scene>) =
            IncluderSync.findMatch(windows, { _, _ -> }, { _, _ -> fail() }) { start, dub ->
                when {
                    start != scenes[2].startMs -> FloatArray(music.size)
                    dub -> shifted(music, -220)
                    else -> music
                }
            }
        assertNull(match(scenes))
        assertEquals(-220L, match(listOf(scenes[2]))?.offsetMs)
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
