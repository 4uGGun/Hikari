package app.hikari.ui.player

import app.hikari.ui.player.IncluderHybridSync.Conflict
import app.hikari.ui.player.IncluderHybridSync.Insufficient
import app.hikari.ui.player.IncluderHybridSync.Modality
import app.hikari.ui.player.IncluderHybridSync.Observation
import app.hikari.ui.player.IncluderHybridSync.Offset
import app.hikari.ui.player.IncluderHybridSync.Pcm
import app.hikari.ui.player.IncluderHybridSync.decide
import app.hikari.ui.player.IncluderSync.Scene
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridSyncFastPathTest {
    private val scenes = listOf(50_000L, 370_000L, 780_000L, 940_000L).map { Scene("story", it) }
    private fun audio(time: Long, lag: Long = 430L) =
        Observation(Modality.AUDIO, time, lag, 0.91, 0.875, 0.78, 10)

    @Test fun weakEvidenceCanConfirmButNotCreateOrVetoAnOffset() {
        val anchor = audio(90_000)
        val medium = audio(500_000, 440).copy(confidence = 0.68)
        val pcm = Pcm(850_000, 420, strong = false)
        assertEquals(Offset(430), decide(listOf(anchor, medium)))
        assertEquals(Offset(430), decide(listOf(anchor), listOf(pcm)))
        assertEquals(Insufficient, decide(listOf(medium), listOf(pcm)))
        assertEquals(Insufficient, decide(listOf(anchor), listOf(pcm.copy(sceneMs = anchor.sceneMs))))
        val pair = listOf(anchor, audio(370_000))
        assertEquals(Offset(430), decide(pair, listOf(pcm.copy(lagMs = -1_000))))
        assertEquals(Conflict, decide(pair, listOf(pcm.copy(lagMs = -1_000, strong = true))))
    }

    @Test fun noStrongStoryEvidenceMeansNoAutomaticOffset() {
        val opening = audio(90_000)
        val story = audio(340_000)
        val theme = setOf(opening.sceneMs)
        assertEquals(Insufficient, decide(listOf(opening), listOf(Pcm(story.sceneMs, 430, false)), theme))
        assertEquals(Insufficient, decide(listOf(opening, story), openingTimes = theme + story.sceneMs))
        assertEquals(Offset(430), decide(listOf(opening, story), openingTimes = theme))
        assertEquals(Conflict, decide(listOf(opening, story.copy(lagMs = -310)), openingTimes = theme))
    }

    // Each scene has its own changing melody. Five seconds is shorter than the six-second
    // transient-detector minimum and exercises the independent landmark matcher.
    private fun sound(start: Long, dub: Boolean, lag: Int = 430): FloatArray {
        val random = Random(start)
        val signal = FloatArray(5 * 16_000)
        var at = 0
        while (at < signal.size) {
            val n = minOf(signal.size - at, random.nextInt(1_200, 3_900))
            val f = random.nextInt(300, 2_800)
            val g = random.nextInt(500, 3_700)
            repeat(n) { i ->
                val t = 2 * PI * i / 16_000
                signal[at + i] = ((1.0 - i.toDouble() / n) * (0.50 * sin(f * t) + 0.32 * sin(g * t))).toFloat()
            }
            at += n
        }
        return if (!dub) signal else FloatArray(signal.size) { signal.getOrElse(it - lag * 16) { 0f } }
    }

    private fun frames(start: Long, dub: Boolean): List<VideoFrame> =
        List(32) { i ->
            val random = Random(start + i)
            val blocks = ByteArray(64) { random.nextInt(20, 230).toByte() }
            val image = ByteArray(64 * 64) { blocks[(it / 512) * 8 + (it % 64) / 8] }
            VideoFrame(start + i * 100 + (if (dub) 430 else 0), image, 64, 64)
        }

    @Test fun clippedAudioAndOneDistantVisualGuardAvoidRedundantDecodes() = runBlocking {
        val reads = mutableListOf<Long>()
        val video = mutableListOf<Long>()
        val ordered = scenes.mapIndexed { i, scene -> scene.copy(aniSkipOpening = i == 1) }
        val result = alignHybrid(ordered, samples = { start, dub ->
            reads += start
            sound(start, dub)
        }, frames = { start, dub ->
            video += start
            frames(start, dub)
        })
        assertEquals(Offset(430), result.decision)
        assertEquals(listOf(50_000L, 50_000L, 370_000L, 370_000L), reads)
        assertEquals(listOf(780_000L, 780_000L), video)
    }

    @Test fun stalledFirstWindowCannotStarveTheNextTwoAndParallelismIsCapped() = runBlocking {
        var running = 0
        var peak = 0
        var cancelled = false
        val result = alignHybrid(scenes.take(3), budgetMs = 4_000, parallelism = 9, samples = { start, dub ->
            try {
                running++
                peak = maxOf(peak, running)
                if (start == scenes.first().startMs) awaitCancellation()
                delay(1)
                sound(start, dub)
            } finally {
                running--
                if (start == scenes.first().startMs) cancelled = true
            }
        })
        assertEquals(Offset(430), result.decision)
        assertEquals(2, peak)
        assertEquals(0, running)
        assertTrue(cancelled)
    }

    @Test fun slowOptionalFramesCannotEraseTwoIndependentAudioMatches() = runBlocking {
        var attempted = false
        val result = alignHybrid(scenes.take(2), budgetMs = 4_000, samples = { start, dub ->
            sound(start, dub)
        }, frames = { _, _ ->
            attempted = true
            awaitCancellation()
        })
        assertTrue(attempted)
        assertEquals(Offset(430), result.decision)
    }

    @Test fun aThirdSceneCanExposeALaterCutEvenWithUnsupportedVideo() = runBlocking {
        val result = alignHybrid(scenes.take(3), samples = { start, dub ->
            sound(start, dub, if (start == scenes[2].startMs) -620 else 430)
        }, frames = { _, _ -> emptyList() })
        assertEquals(Conflict, result.decision)
    }

    @Test fun sourceAndAniSkipOpeningAloneAreNotProofOfTheEpisode() = runBlocking {
        val opening = Scene("theme", 90_000L, isOpening = true)
        for (one in listOf(opening, opening.copy(aniSkipOpening = true))) {
            val result = alignHybrid(listOf(one), samples = { start, dub -> sound(start, dub) })
            assertEquals(Insufficient, result.decision)
        }
    }
}
