package app.hikari.ui.player

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningFrameSyncTest {
    private fun frame(scene: Int, timeMs: Long): VideoFrame {
        val random = Random(scene)
        val cells = IntArray(40) { random.nextInt(20, 220) }
        return VideoFrame(timeMs, ByteArray(32 * 32) { i ->
            cells[(i / 32 * 5 / 32) * 8 + (i % 32) * 8 / 32].toByte()
        }, requestedTimeMs = timeMs)
    }

    private fun opening(lag: Long, step: Long, from: Long = 0L, duration: Long = OpeningFrameSync.SCAN_LIMIT_MS): List<VideoFrame> =
        (from until from + duration step step).map { time ->
            val storyTime = time - lag
            frame(if (storyTime >= 0) (storyTime / 500).toInt() else 200 + (time / 500).toInt(), time)
        }

    private fun align(lag: Long): Long? {
        val candidate = requireNotNull(OpeningFrameSync.coarse(opening(0, 1_000), opening(lag, 1_000)))
        val half = OpeningFrameSync.REFINE_WINDOW_MS / 2
        val from = (candidate.referenceAnchorMs - half).coerceAtLeast(0)
        val donorFrom = (candidate.referenceAnchorMs + candidate.offsetMs - half).coerceAtLeast(0)
        return OpeningFrameSync.refine(opening(0, 100, from, half * 2), opening(lag, 100, donorFrom, half * 2), candidate)
    }

    @Test fun leadingFourSecondsAdvanceDonorAndReverseSignRetardsIt() {
        assertEquals(4_000L, align(4_000L))
        assertEquals(-4_000L, align(-4_000L))
    }

    @Test fun appendedFourSecondsDoNotChangeAnIdenticalBeginning() {
        val reference = opening(0L, 1_000L, duration = 1_420_000L)
        val longer = reference + List(4) { i -> frame(i + 9999, 1_420_000L + i * 1_000L) }
        assertEquals(4_000L, longer.last().timeMs - reference.last().timeMs)
        val coarse = requireNotNull(OpeningFrameSync.coarse(
            reference.takeWhile { it.timeMs < OpeningFrameSync.SCAN_LIMIT_MS },
            longer.takeWhile { it.timeMs < OpeningFrameSync.SCAN_LIMIT_MS },
        ))
        assertEquals(0L, coarse.offsetMs)
        assertEquals(0L, align(0L))
    }

    @Test fun sparseLocatorCannotDirectlyApplyAndDenseContradictionIsVetoed() {
        val reference = opening(0L, 1_000L)
        val donor = opening(4_000L, 1_000L)
        val candidate = requireNotNull(OpeningFrameSync.coarse(reference, donor))
        assertNull(OpeningFrameSync.refine(reference, donor, candidate))
        val refFine = opening(0L, 100L, candidate.referenceAnchorMs - 2_000L, 4_000L)
        val wrongFine = opening(1_500L, 100L, candidate.referenceAnchorMs + 4_000L - 2_000L, 4_000L)
        assertNull(OpeningFrameSync.refine(refFine, wrongFine, candidate))
    }

    @Test fun staticBlankAndRepeatingOpeningDoNotSupplyAClock() {
        val blank = List(20) { i -> VideoFrame(i * 1_000L, ByteArray(32 * 32)) }
        val still = List(20) { i -> frame(1, i * 1_000L) }
        val repeated = List(20) { i -> frame(i % 4, i * 1_000L) }
        for (frames in listOf(blank, still, repeated)) assertNull(OpeningFrameSync.coarse(frames, frames))
    }

    @Test fun clippingOrLaterSceneCannotSubstituteForOpeningEvidence() {
        val few = opening(0L, 1_000L, duration = 4_000L)
        assertNull(OpeningFrameSync.coarse(few, few))
        val middle = opening(0L, 1_000L, from = 90_000L)
        assertNull(OpeningFrameSync.coarse(middle, middle))
    }

    @Test fun densePassUsesTrueTimestampForSubsecondShift() {
        val reference = opening(0L, 1_000L)
        val donor = reference.map { it.copy(timeMs = it.timeMs + 4_000L) }.filter { it.timeMs <= 20_000L }
        val candidate = requireNotNull(OpeningFrameSync.coarse(reference, donor))
        val start = candidate.referenceAnchorMs - 2_000L
        val fine = opening(0L, 100L, start, 4_000L)
        val donorCenter = candidate.referenceAnchorMs + candidate.offsetMs
        val shifted = fine.map { it.copy(timeMs = it.timeMs + 4_280L) }
            .filter { it.timeMs in donorCenter - 2_000L until donorCenter + 2_000L }
        assertTrue(abs(requireNotNull(OpeningFrameSync.refine(fine, shifted, candidate)) - 4_280L) <= 1L)
    }
}
