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
import kotlinx.coroutines.test.runTest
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

    @Test fun twoSlowButUsableSourcesStillConfirmAnOffsetWithEitherConcurrency() = runBlocking {
        // Both readers finish within the decoder's own deadline. Their combined 6.3 s
        // exceeded the old 5.17–6 s per-pair slot before the matching code could even run.
        val targets = scenes.take(2)
        val excerpts = targets.associate { it.startMs to listOf(sound(it.startMs, false), sound(it.startMs, true)) }
        for (width in 1..2) {
            var reading = 0
            var peak = 0
            val reads = mutableListOf<Pair<Long, Boolean>>()
            val result = alignHybrid(targets, samples = { start, dub ->
                reads += start to dub
                reading++
                peak = maxOf(peak, reading)
                try {
                    delay(3_150L)
                    excerpts.getValue(start)[if (dub) 1 else 0]
                } finally {
                    reading--
                }
            }, frames = { _, _ -> emptyList() }, parallelism = width)
            assertEquals("concurrency=$width, $result", Offset(430), result.decision)
            assertEquals(targets.flatMap { listOf(it.startMs to false, it.startMs to true) }.toSet(), reads.toSet())
            assertEquals(4, reads.size)
            assertEquals(width, peak)
            assertEquals(0, reading)
        }
    }

    @Test fun timeoutDistinguishesTheDecoderFromTheWindowAndNamesTheActiveRead() = runTest {
        val target = scenes.take(1)
        val picture = sound(target[0].startMs, false)
        val decoder = alignHybrid(target, samples = { _, dub ->
            if (dub) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
            picture
        })
        assertEquals(Insufficient, decoder.decision)
        assertTrue(decoder.status, "озвучка: ${SyncProbeIssue.TIMEOUT.label}" in decoder.status)

        for (stallOnDub in listOf(false, true)) {
            val result = alignHybrid(target, samples = { _, dub ->
                if (dub == stallOnDub) awaitCancellation()
                picture
            })
            assertEquals(Insufficient, result.decision)
            val side = if (stallOnDub) "озвучка" else "звук видео"
            assertTrue(result.status, "$side: истёк лимит проверки фрагмента" in result.status)
        }
    }

    @Test fun missingReferenceAudioAndFrameTimeoutReportBothReferenceFailures() = runTest {
        val targets = scenes.take(2)
        val audioReads = mutableListOf<Pair<Long, Boolean>>()
        val frameReads = mutableListOf<Pair<Long, Boolean>>()
        val result = alignHybrid(targets, samples = { start, dub ->
            audioReads += start to dub
            throw SyncProbeFailure(SyncProbeIssue.NO_TRACK)
        }, frames = { start, dub ->
            frameReads += start to dub
            throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
        })
        assertEquals(Insufficient, result.decision)
        assertTrue(result.status, result.status.startsWith("не удалось сопоставить фрагменты"))
        assertTrue(result.status, "звук видео: ${SyncProbeIssue.NO_TRACK.label}" in result.status)
        assertTrue(result.status, "кадры видео: ${SyncProbeIssue.TIMEOUT.label}" in result.status)
        val referenceReads = targets.map { it.startMs to false }
        assertEquals(referenceReads, audioReads)
        assertEquals(referenceReads, frameReads)
    }

    @Test fun twoSlowFramePairsCanConfirmAnOffsetWhenAudioIsUnavailable() = runBlocking {
        val targets = scenes.take(2)
        val images = targets.associate { it.startMs to listOf(frames(it.startMs, false), frames(it.startMs, true)) }
        val audioReads = mutableListOf<Pair<Long, Boolean>>()
        val reads = mutableListOf<Pair<Long, Boolean>>()
        val result = alignHybrid(targets, samples = { start, dub ->
            audioReads += start to dub
            throw SyncProbeFailure(SyncProbeIssue.NO_TRACK)
        }, frames = { start, dub ->
            reads += start to dub
            // Both captures are valid; together they would exceed the old 4.166 s slot
            // before a visual comparison could run.
            delay(2_200L)
            images.getValue(start)[if (dub) 1 else 0]
        })
        assertEquals(result.status, Offset(430), result.decision)
        assertEquals(targets.map { it.startMs to false }, audioReads)
        assertEquals(targets.flatMap { listOf(it.startMs to false, it.startMs to true) }, reads)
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
