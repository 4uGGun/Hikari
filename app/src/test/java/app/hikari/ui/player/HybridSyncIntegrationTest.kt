package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two independent synthetic releases. No media files, Android codecs or real network. */
class HybridSyncIntegrationTest {
    private val scenes = listOf(100_000L, 500_000L, 900_000L).mapIndexed { i, t ->
        IncluderSync.Scene("scene$i", t)
    }

    private fun assertNear(message: String, expected: Int, actual: Long?, tolerance: Int = 50) {
        assertTrue("$message: expected $expected ± $tolerance, got $actual",
            actual != null && abs(actual - expected) <= tolerance)
    }

    // Reproducible, generated here (no media files or network). The two "actors" have
    // different pitches, syllable timing and levels, but the edit shares a score.
    private fun score(seed: Int, seconds: Int = 18): FloatArray {
        val rng = Random(seed)
        val out = FloatArray(seconds * 16_000)
        var at = 0
        while (at < out.size) {
            val n = minOf(out.size - at, rng.nextInt(1_750, 5_800))
            val f = rng.nextInt(260, 2_500)
            val g = rng.nextInt(550, 3_900)
            val gain = rng.nextDouble(0.13, 0.32)
            repeat(n) { i ->
                val t = 2 * PI * i / 16_000
                val env = minOf(1.0, i / 120.0) * (1.0 - i.toDouble() / n)
                val tap = if (i < 420) (rng.nextFloat() - 0.5) * (1 - i / 420.0) else 0.0
                out[at + i] = (gain * env * (sin(f * t) + 0.6 * sin(g * t) + tap)).toFloat()
            }
            at += n
        }
        return out
    }

    private fun dubbed(score: FloatArray, lagMs: Int, actor: Int): FloatArray {
        val rng = Random(actor)
        val input = FloatArray(score.size) { i -> (score.getOrNull(i - lagMs * 16) ?: 0f) * 0.76f }
        var at = 0
        while (at < input.size) {
            val f = rng.nextInt(115, 270)
            val n = minOf(input.size - at, rng.nextInt(1_100, 4_000))
            repeat(n) { i ->
                val t = 2 * PI * i / 16_000
                val voice = sin(f * t) + 0.5 * sin(f * 2 * t) + 0.3 * sin(f * 3 * t)
                input[at + i] += (0.13 * sin(PI * i / n) * voice).toFloat()
            }
            at += n + rng.nextInt(0, 900)
        }
        return input
    }

    // A held background plus moving cels. Evaluate in relative coordinates so the
    // "other release" is rasterised independently, not a byte copy of the first.
    private fun cel(tick: Int, w: Int, h: Int, seed: Int, lowQuality: Boolean): ByteArray {
        val rng = Random(seed + tick / 7)
        val cells = IntArray(8 * 5) { rng.nextInt(18, 194) }
        val cx = (tick * 11 + seed) % 80
        val cy = (tick * 3 + seed) % 45
        return ByteArray(w * h) { offset ->
            val x = (offset % w) * 80 / w
            val y = (offset / w) * 45 / h
            val base = cells[(y / 9) * 8 + x / 10]
            val raw = if (abs(x - cx) < 10 && abs(y - cy) < 9) 238 else base
            val luma = if (lowQuality) ((raw * 3 / 4 + 30) / 8) * 8 else raw
            luma.toByte()
        }
    }

    private fun frames(seed: Int, lag: Int, dub: Boolean, start: Long = 0): List<VideoFrame> {
        val w = if (dub) 80 else 160
        val h = if (dub) 45 else 90
        return List(40) { i ->
            val tick = 20 + i - if (dub) lag / 100 else 0
            VideoFrame(start + i * 100L, cel(tick, w, h, seed, dub), w, h)
        }
    }

    private fun clip(start: Long, lag: Int, dub: Boolean): FloatArray {
        val track = score(378 + scenes.indexOfFirst { it.startMs == start })
        return if (dub) dubbed(track, lag, 77) else dubbed(track, 0, 44)
    }

    private fun masked(start: Long, lag: Int, dub: Boolean): FloatArray {
        val track = clip(start, lag, dub)
        val actor = dubbed(FloatArray(track.size), 0, if (dub) 11 else 9)
        return FloatArray(track.size) { i -> 0.6f * track[i] + 2.5f * actor[i] }
    }

    @Test fun independentlyRasterisedPictureAndDifferentVoicesFindBothSigns() = runBlocking {
        for (lag in listOf(-1_200, 1_400)) {
            val video = IncluderVisualFingerprint.match(frames(433, lag, false), frames(433, lag, true))
            val audio = IncluderAudioFingerprint.match(masked(100_000L, lag, false), masked(100_000L, lag, true))
            assertNear("visual $lag", lag, video?.offsetMs, 100)
            assertNear("audio $lag", lag, audio?.offsetMs)
            val result = alignHybrid(
                scenes, samples = { start, dub -> masked(start, lag, dub) },
                frames = { start, dub -> frames(433 + (start / 100_000).toInt(), lag, dub, start) },
            )
            assertNear("fusion: $result", lag, (result.decision as? IncluderHybridSync.Offset)?.offsetMs)
        }
    }

    @Test fun aSharedMusicBedCannotOverrideAClearContradictoryCut() = runBlocking {
        val result = alignHybrid(
            scenes, samples = { start, dub -> clip(start, 900, dub) },
            frames = { start, dub -> frames(433 + (start / 100_000).toInt(), -1_200, dub, start) },
        )
        assertEquals(IncluderHybridSync.Conflict, result.decision)
    }

    @Test fun identicalOpeningInAnotherEditMustNotOverrideTheRestOfTheEpisode() = runBlocking {
        // The old single-anchor shortcut returned +1100 without reading either scene after the OP.
        val windows = scenes.mapIndexed { i, scene -> scene.copy(aniSkipOpening = i == 0) }
        val read = mutableSetOf<Long>()
        val result = alignHybrid(windows, samples = { start, dub ->
            read += start
            val track = score((start / 100_000).toInt() + 92)
            val lag = if (!dub) 0 else if (start == windows.first().startMs) 1_100 else -650
            FloatArray(track.size) { track.getOrNull(it - lag * 16) ?: 0f }
        })
        assertTrue("Cannot decide from a shared OP only", read.any { it != windows.first().startMs })
        assertEquals(IncluderHybridSync.Conflict, result.decision)
    }

    @Test fun aSharedOpeningWithUnrelatedDialogueDoesNotSetAnEpisodeWideOffset() = runBlocking {
        val windows = scenes.mapIndexed { i, scene -> scene.copy(aniSkipOpening = i == 0) }
        val song = score(93)
        val donor = FloatArray(song.size) { song.getOrNull(it - 1_100 * 16) ?: 0f }
        val result = alignHybrid(windows, samples = { start, dub ->
            if (start == windows.first().startMs) {
                if (dub) donor else song
            } else {
                score((start / 100_000).toInt() + if (dub) 600 else 300)
            }
        })
        assertTrue("The OP must itself be a convincing but insufficient match",
            (IncluderSync.analyse(song, donor) as? IncluderSync.Evidence.Aligned)?.uniqueOpening == true)
        assertEquals(IncluderHybridSync.Insufficient, result.decision)
    }

    @Test fun aChangingDelayIsNotAppliedAsOneConstantOffset() = runBlocking {
        val result = alignHybrid(scenes, samples = { start, dub ->
            val lag = 200 + scenes.indexOfFirst { it.startMs == start } * 400
            clip(start, lag, dub)
        })
        val drift = result.decision as? IncluderHybridSync.Drift
        assertTrue("Changing lag: $result", drift != null && abs(drift.ppm - 1_000.0) < 40.0)
    }

    @Test fun unavailableVideoAndAudioOnlyTracksStillAllowClearAudio() = runBlocking {
        val audio: suspend (Long, Boolean) -> FloatArray = { start, dub -> clip(start, 730, dub) }
        val audioOnly = alignHybrid(scenes, samples = audio)
        val unsupported = alignHybrid(scenes, samples = audio, frames = { _, _ -> error("unsupported codec") })
        for (result in listOf(audioOnly, unsupported)) {
            assertNear("audio fallback: $result", 730, (result.decision as? IncluderHybridSync.Offset)?.offsetMs)
        }
    }

    @Test fun shortPcmAndRepeatedFramesCannotCreateAFalseAnchor() = runBlocking {
        val clip = score(90, seconds = 1)
        val still = cel(40, 80, 45, 70, false)
        val frames = List(40) { VideoFrame(it * 100L, still, 80, 45) }
        val result = alignHybrid(scenes, samples = { _, _ -> clip }, frames = { _, _ -> frames })
        assertEquals(IncluderHybridSync.Insufficient, result.decision)
    }

    @Test fun overlappingReadsDoNotConfirmTheSameSceneTwice() = runBlocking {
        val overlapping = listOf(IncluderSync.Scene("first", 100_000), IncluderSync.Scene("same", 105_000))
        val result = alignHybrid(overlapping, samples = { start, dub -> clip(start, 730, dub) })
        assertEquals(IncluderHybridSync.Insufficient, result.decision)
    }

    @Test fun aLargeLagRecentresTheDonorButIsNeverAddedToItsTimestampsTwice() = runBlocking {
        val lag = 4_300
        val donors = mutableListOf<Long>()
        val result = alignHybrid(
            scenes, samples = { start, dub -> clip(start, lag, dub) },
            frames = { start, dub ->
                val origin = scenes.minBy { abs(it.startMs - start) }.startMs
                if (dub) donors += start - origin
                // The same cels were requested in the two releases. Their actual PTS already differ.
                frames(433 + (origin / 100_000).toInt(), 0, dub, start + 7_000)
            },
        )
        assertTrue("No video corroboration", donors.isNotEmpty())
        donors.forEach { assertNear("requested donor", lag, it) }
        assertNear("large lag: $result", lag, (result.decision as? IncluderHybridSync.Offset)?.offsetMs)
    }

    @Test fun stalePlaybackAndExplicitCancellationAreNotSilentlyRetried() = runBlocking {
        var current = true
        var reads = 0
        val stale = runCatching {
            alignHybrid(scenes, samples = { _, _ ->
                reads++
                current = false
                FloatArray(0)
            }, wanted = { current })
        }.exceptionOrNull()
        assertTrue("stale playback: $stale", stale is CancellationException)
        assertEquals(1, reads)
        val cancelled = runCatching {
            alignHybrid(scenes, samples = { _, _ ->
                reads++
                throw CancellationException("new episode")
            })
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertEquals(2, reads)
    }

    @Test fun totalTimeoutLeavesTheCurrentOffsetUntouched() = runTest {
        val result = alignHybrid(scenes, samples = { _, _ -> awaitCancellation() }, budgetMs = 40)
        assertEquals(IncluderHybridSync.Insufficient, result.decision)
    }

    @Test fun matchingThemeSongsDoNotValidateAnUnrelatedEpisodeWithOrWithoutChapterMarks() = runBlocking {
        val op = TimeStamp(18.0, 108.0, "Opening", ChapterType.Opening)
        val ed = TimeStamp(1350.0, 1440.0, "Ending", ChapterType.Ending)
        for ((marks, verified) in listOf(
            listOf(op, ed) to listOf(op), listOf(op, ed) to emptyList(), emptyList<TimeStamp>() to emptyList(),
        )) {
            // In 1.22.11 both the fallback 48s/1375s and the annotated OP/ED landed on common songs.
            val windows = IncluderSync.syncScenes(380_000, 1_440_000, marks, verified)
            val read = mutableSetOf<Long>()
            val result = alignHybrid(windows, samples = { start, dub ->
                if (!dub) read += start
                val center = start + IncluderSync.WINDOW_MS / 2
                val theme = center in 18_000L..108_000L || center in 1_350_000L..1_440_000L
                val seed = (start / 1_000).toInt() + 157 + if (dub && !theme) 900 else 0
                dubbed(score(seed), if (dub) 900 else 0, if (dub) 81 else 44)
            })
            assertTrue("No story sampled: $read", read.any { it in 108_000L..1_330_000L })
            assertTrue("Shared credits with $marks and $verified: $result", result.decision !is IncluderHybridSync.Offset)
        }
    }

    @Test fun twoIndependentFiveSecondPartialReadsCanStillProveBothSigns() = runBlocking {
        for (lag in listOf(-1_200, 1_400)) {
            val result = alignHybrid(scenes.take(2), samples = { start, dub ->
                val effects = score((start / 100_000L).toInt() + 157, 5)
                dubbed(effects, if (dub) lag else 0, if (dub) 81 else 44)
            })
            assertNear("Clipped input: $result", lag, (result.decision as? IncluderHybridSync.Offset)?.offsetMs)
        }
    }

    @Test fun conflictingTransientPeaksInLoudDialogueDoNotVetoTwoReliableLandmarkMatches() = runBlocking {
        // A foreground syllable masks the first transient alignment but not the common background.
        for ((lag, gain) in listOf(-1_200 to 2f, 1_400 to 2.5f)) {
            val result = alignHybrid(scenes.take(2), samples = { start, dub ->
                val first = start == scenes.first().startMs
                val effects = score(if (first) 100 else 283, 9)
                val raw = dubbed(effects, if (dub) lag else 0, if (dub) 81 else 44)
                if (first) {
                    val actor = dubbed(FloatArray(raw.size), 0, if (dub) 11 else 9)
                    FloatArray(raw.size) { i -> raw[i] * 0.6f + actor[i] * gain }
                } else raw
            })
            assertNear("Loud dialogue: $result", lag, (result.decision as? IncluderHybridSync.Offset)?.offsetMs)
        }
    }
}
