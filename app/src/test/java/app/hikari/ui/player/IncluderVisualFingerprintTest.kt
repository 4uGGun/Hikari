package app.hikari.ui.player

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncluderVisualFingerprintTest {
    /** Each synthetic scene is made from the same 8×5 cells at both resolutions. */
    private fun frame(
        scene: Int, time: Long, w: Int = 32, h: Int = 32, grade: Boolean = false,
    ): VideoFrame {
        val random = Random(scene)
        val cells = IntArray(40) { random.nextInt(20, 220) }
        val luma = ByteArray(w * h) { i ->
            val y = i / w
            val x = i % w
            val value = cells[((2 * y + 1) * 5 / (2 * h)) * 8 + (2 * x + 1) * 8 / (2 * w)]
            (if (grade) value * 3 / 4 + 30 + random.nextInt(-3, 4) else value).toByte()
        }
        return VideoFrame(time, luma, w, h)
    }

    private fun frames(size: Int = 16, lag: Long = 0) =
        List(size) { i -> frame(i, 2_000 + i * 125L + lag) }

    @Test
    fun luminosityResolutionAndIndependentPresentationTimesDoNotChangeTheLagSign() {
        val picture = List(16) { i -> frame(i, 2_000 + i * 125L, 160, 90) }
        val other = List(16) { i -> frame(i, 2_735 + i * 125L, 80, 45, grade = true) }
        val positive = requireNotNull(IncluderVisualFingerprint.match(picture, other))
        assertEquals(735L, positive.offsetMs)
        assertEquals(125L, positive.resolutionMs)
        assertTrue(positive.matches >= 10)
        assertTrue(positive.confidence in 0.65..1.0)
        assertTrue(positive.coverage in 0.3..1.0)
        assertTrue(positive.margin in 0.15..1.0)
        assertEquals(-735L, IncluderVisualFingerprint.match(other, picture)?.offsetMs)
        assertEquals(0L, IncluderVisualFingerprint.match(picture, picture, 0)?.offsetMs)
    }

    @Test
    fun lagIsFoundFromContentNotListIndicesAndSurvivesDroppedFrames() {
        val picture = frames(24)
        val shifted = List(24) { i -> frame(i - 6, 2_000 + i * 125L + (i % 3 - 1) * 9L, grade = true) }
            .filterIndexed { i, _ -> i !in listOf(9, 14, 17) }
        val result = requireNotNull(IncluderVisualFingerprint.match(picture, shifted))
        assertTrue(abs(result.offsetMs - 750L) <= 10L)
        assertTrue(result.matches >= 12)
        assertNull(IncluderVisualFingerprint.match(picture, shifted, 700L))
    }

    @Test
    fun aHeldDrawingContributesOnceAndDistinctSceneCutsStillAgree() {
        val picture = List(40) { i -> frame(i / 6, i * 100L) }
        val other = List(40) { i -> frame((i + 2) / 6, i * 100L, grade = true) }
        val result = requireNotNull(IncluderVisualFingerprint.match(picture, other))
        assertEquals(-200L, result.offsetMs)
        assertTrue(result.matches in 4..7)
    }

    @Test
    fun blanksStaticFramesAndRepeatingPatternsCannotSetAClock() {
        val black = List(24) { i -> VideoFrame(i * 100L, ByteArray(1024) { (it % 5).toByte() }) }
        val still = List(24) { i -> frame(1, i * 100L, grade = i % 2 == 0) }
        val loop = List(24) { i -> frame(i % 6, i * 100L) }
        for (sample in listOf(black, still, loop)) {
            assertNull(IncluderVisualFingerprint.match(sample, sample))
        }
        assertNull(IncluderVisualFingerprint.match(frames(3), frames(3, 125)))
    }

    @Test
    fun editsUnrelatedScenesAndAmbiguousRepeatedSegmentsAreRejected() {
        val picture = frames()
        val edit = picture.mapIndexed { i, f -> f.copy(timeMs = f.timeMs + if (i < 9) 250L else 1_250L) }
        val unrelated = List(16) { i -> frame(i + 100, i * 125L) }
        val repeated = picture + picture.map { it.copy(timeMs = it.timeMs + 2_500) }
        assertNull(IncluderVisualFingerprint.match(picture, edit))
        assertNull(IncluderVisualFingerprint.match(picture, unrelated))
        assertNull(IncluderVisualFingerprint.match(picture, repeated))
    }

    @Test
    fun aBriefContradictoryCutIsNotOutvotedByAMuchLongerPart() {
        val picture = frames()
        val cut = picture.mapIndexed { i, frame -> if (i < 14) frame else frame.copy(timeMs = frame.timeMs + 800) }
        assertNull(IncluderVisualFingerprint.match(picture, cut))
    }

    @Test
    fun actual25FpsTimestampsAlternateAroundTheRealSamplingRate() {
        val picture = frames(40).mapIndexed { i, f -> f.copy(timeMs = 100L * i + if (i % 2 == 1) 20L else 0L) }
        val dub = picture.map { it.copy(timeMs = it.timeMs + 360) }
        val match = requireNotNull(IncluderVisualFingerprint.match(picture, dub))
        assertEquals(360L, match.offsetMs)
        assertEquals(100L, match.resolutionMs)
    }

    @Test
    fun badOrDuplicateTimestampsAndInvalidPlanesDoNotManufactureEvidence() {
        val sample = frames()
        assertNull(IncluderVisualFingerprint.match(sample, sample.map { it.copy(timeMs = 0) }))
        assertNull(IncluderVisualFingerprint.match(sample, sample.map { it.copy(timeMs = Long.MIN_VALUE) }))
        assertNull(IncluderVisualFingerprint.match(sample, sample.map { it.copy(width = Int.MAX_VALUE) }))
        assertNull(IncluderVisualFingerprint.match(sample, sample.map { it.copy(luma = ByteArray(16)) }))
        assertNull(IncluderVisualFingerprint.match(sample, sample, -1))
    }
}
