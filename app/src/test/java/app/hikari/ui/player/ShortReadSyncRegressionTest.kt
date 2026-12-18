package app.hikari.ui.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Reads really seek: the same underlying event lives at donor PTS = picture PTS + lag. */
class ShortReadSyncRegressionTest {
    private val first = IncluderSync.Scene("story A", 90_000)
    private val second = IncluderSync.Scene("story B", 390_000)

    // Lazily synthesize only touched seconds; no silence padding, fake timestamps or repeated OP.
    private class Episode {
        private val seconds = mutableMapOf<Pair<Int, Long>, FloatArray>()
        fun excerpt(startMs: Long, edition: Int, secondsRead: Int): FloatArray {
            val result = FloatArray(secondsRead * 16_000)
            var cursor = startMs * 16
            var copied = 0
            while (copied < result.size) {
                val second = cursor / 16_000
                val within = (cursor % 16_000).toInt()
                val wave = seconds.getOrPut(edition to second) {
                    val random = Random((second + 2017) * 723_447_711L + edition * 1_003)
                    val block = FloatArray(16_000)
                    var at = 0
                    while (at < block.size) {
                        val n = minOf(block.size - at, random.nextInt(1_200, 3_900))
                        val f = random.nextInt(300, 2_800)
                        val g = random.nextInt(500, 3_700)
                        repeat(n) { i ->
                            val t = 2 * PI * i / 16_000
                            block[at + i] = ((1.0 - i.toDouble() / n) *
                                (0.50 * sin(f * t) + 0.32 * sin(g * t))).toFloat()
                        }
                        at += n
                    }
                    block
                }
                val n = minOf(wave.size - within, result.size - copied)
                wave.copyInto(result, copied, within, within + n)
                copied += n
                cursor += n
            }
            return result
        }
    }

    private suspend fun probe(
        lag: Long, scenes: List<IncluderSync.Scene>, secondsRead: Int = 5, unrelatedSecond: Boolean = false,
    ): Pair<HybridResult, List<Long>> {
        val episode = Episode()
        val donorReads = mutableListOf<Long>()
        val result = alignHybrid(scenes, samples = { start, donor ->
            if (donor) donorReads += start
            val edition = if (donor && unrelatedSecond && start > 240_000) 2 else 1
            episode.excerpt(start - if (donor) lag else 0L, edition, secondsRead)
        })
        return result to donorReads.filter { read -> scenes.none { it.startMs == read } }
    }

    @Test fun bothSignsRecoveredOutsideTheOrdinaryRangeForShortAndLongReads() = runBlocking {
        for ((seconds, lag) in listOf(5 to 2_700L, 5 to -2_700L, 14 to 10_430L, 14 to -10_430L)) {
            val (result, extraDonorReads) = probe(lag, listOf(first, second), secondsRead = seconds)
            val recovered = (result.decision as? IncluderHybridSync.Offset)?.offsetMs
            assertTrue("expected ${lag}ms; got $result", recovered != null && abs(recovered - lag) <= 25L)
            assertTrue("extra reads: $extraDonorReads", extraDonorReads.size in 2..3)
            assertTrue("a different story scene must confirm the same signed lag", extraDonorReads.any {
                abs(it - second.startMs) < 15_000
            })
        }
    }

    @Test fun aClearVisualDisagreementVetoesAnOtherwiseConfirmedWideAudioOffset() = runBlocking {
        val episode = Episode()
        val queries = mutableListOf<Long>()
        val result = alignHybrid(listOf(first, second), samples = { start, donor ->
            episode.excerpt(start - if (donor) 2_700L else 0L, 1, 5)
        }, frames = { start, donor ->
            if (donor) queries += start
            List(40) { i ->
                val pts = start + i * 100L
                val random = Random((pts - if (donor) 2_000L else 0L) / 100)
                val blocks = ByteArray(64) { random.nextInt(20, 230).toByte() }
                val image = ByteArray(64 * 64) { blocks[(it / 512) * 8 + (it % 64) / 8] }
                VideoFrame(pts, image, 64, 64)
            }
        })
        assertTrue("visual veto must operate on the widened audio proposal, got $queries",
            queries.any { kotlin.math.abs(it - first.startMs - 2_700L) <= 25L })
        assertEquals(IncluderHybridSync.Conflict, result.decision)
    }

    @Test fun oneMatchingStoryCannotOverruleAnUnrelatedSecondScene() = runBlocking {
        val (result, extraDonorReads) = probe(2_700L, listOf(first, second), unrelatedSecond = true)
        assertFalse("Cross-episode false positive: $result", result.decision is IncluderHybridSync.Offset)
        assertTrue("unbounded donor search: $extraDonorReads", extraDonorReads.size <= 3)
    }

    @Test fun anOpeningAndItsRepriseCannotEnableWideSearch() = runBlocking {
        val windows = listOf(first.copy(isOpening = true), second.copy(aniSkipOpening = true))
        val (result, extraDonorReads) = probe(2_700L, windows)
        assertFalse("OP alone: $result", result.decision is IncluderHybridSync.Offset)
        assertTrue("unnecessary donor reads: $extraDonorReads", extraDonorReads.isEmpty())
    }

    @Test fun singleStorySceneCannotSetEpisodeWideOffset() = runBlocking {
        val (result, extraDonorReads) = probe(-2_700L, listOf(first))
        assertFalse("one scene: $result", result.decision is IncluderHybridSync.Offset)
        assertTrue("unnecessary donor reads: $extraDonorReads", extraDonorReads.isEmpty())
    }
}
