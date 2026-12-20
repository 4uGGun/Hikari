package app.hikari.ui.player

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class ShadowCaptureDensityTest {
    @Test fun onlyExplicitShadowPlansMayExceedForegroundLimits() {
        assertNull(SyncFrameCapturePlan().shadowMode)
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan(windowMs = 18_000L, stepMs = 40L) }
        val dense = SyncFrameCapturePlan.shadowDense(18_000L)
        val sparse = SyncFrameCapturePlan.shadowSparse(40_000L)
        val fine = SyncFrameCapturePlan.shadowFine(20_400L)
        assertEquals(40L, dense.stepMs)
        assertEquals(400L, sparse.stepMs)
        assertEquals(100L, fine.stepMs)
        for (plan in listOf(sparse, fine, dense)) {
            assertTrue(plan.canStartAt(27_170L))
            assertTrue(plan.canStartAt(0L))
            assertFalse(plan.canRetainOpeningDetails(0L))
            assertFalse(plan.canStartAt(Long.MAX_VALUE))
            assertThrows(IllegalArgumentException::class.java) { plan.copy(lateOpening = true) }
        }
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan.shadowDense(18_001L) }
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan.shadowSparse(40_001L) }
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan.shadowFine(24_001L) }
        assertThrows(IllegalArgumentException::class.java) { sparse.copy(stepMs = 40L) }
    }

    @Test fun denseRetainsObservedCodecPtsAt23976FpsWithoutFillingMissingTargets() {
        val start = 25_197L
        val window = 3_000L
        val samples = CpuFrameSampling(start, SyncFrameCapturePlan.shadowDense(window), true)
        val observedMs = mutableSetOf<Long>()
        var actualReads = 0
        for (i in -1L..80L) {
            val pts = start * 1000L + i * 41_708L + 7_300L
            observedMs += pts / 1000L
            repeat(2) { samples.offer(pts) { actualReads++; ByteArray(4096) } }
        }
        val rows = samples.frames()
        assertTrue(samples.complete)
        assertNull(samples.openingDetails())
        assertEquals(rows.size, actualReads)
        assertEquals(start + 7, rows.first().timeMs)
        assertTrue(rows.size in 70..73)
        assertTrue(rows.zipWithNext().all { (a,b) -> b.timeMs > a.timeMs })
        assertTrue(rows.all { it.timeMs in observedMs && it.timeMs in start until start + window })
        assertTrue(rows.any { it.timeMs != it.requestedTimeMs })
        assertTrue(usableNativeDenseFrames(start, window, rows))
    }

    @Test fun thirtyFpsCanProduceMixed33And67msGapsWithoutInventingFrames() {
        val s = CpuFrameSampling(0L, SyncFrameCapturePlan.shadowDense(), false)
        for (i in 0L..100L) s.offer(i * 33_367L) { ByteArray(4096) }
        val rows = s.frames()
        assertTrue(rows.zipWithNext().any { (a,b) -> b.timeMs - a.timeMs >= 66L })
        assertTrue(usableNativeDenseFrames(0L, 3_000L, rows))
    }

    @Test fun missingNativeDensityWrongDimensionsOrUncoveredTailCannotVote() {
        val start = 6_000L
        val window = 3_000L
        fun sample(period: Long) = CpuFrameSampling(start, SyncFrameCapturePlan.shadowDense(window), false).let { s ->
            for (p in 0L..window step period) s.offer((p + start) * 1000L) { ByteArray(4096) }
            s.frames()
        }
        val full = sample(40L)
        assertTrue(usableNativeDenseFrames(start, window, full))
        assertFalse(usableNativeDenseFrames(start, window, sample(100L)))
        assertFalse(usableNativeDenseFrames(start, window, full.dropLast(4)))
        assertFalse(usableNativeDenseFrames(start, window, full.filter { it.timeMs !in 7_200L..7_440L }))
        assertFalse(usableNativeDenseFrames(start, window, full.map { it.copy(width = 32, height = 32) }))
        assertFalse(usableNativeDenseFrames(start, window, full.map { it.copy(luma = ByteArray(1024)) }))
        assertFalse(usableNativeDenseFrames(start, window, listOf(full.first()) + full.drop(1).map { full.first() }))
    }

    @Test fun sparseWideArbitraryAbsoluteClipHasOneObservationPerRealSourcePicture() {
        val start = 12_327L
        val plan = SyncFrameCapturePlan.shadowSparse(40_000L)
        val samples = CpuFrameSampling(start, plan, true)
        for (ms in (start - 20)..(start + 40_030) step 40L) samples.offer(ms * 1_000L) { ByteArray(1024) }
        val rows = samples.frames()
        assertEquals(100, rows.size)
        assertEquals(start + 20, rows.first().timeMs)
        assertEquals(start + 39_620, rows.last().timeMs)
        assertTrue(rows.all { it.width == 32 && it.height == 32 && it.luma.size == 1024 })
        assertNull(samples.openingDetails())
    }

    @Test fun denseSamplesNativePlaneNotThirtyTwoPixelThumbnail() {
        val rowStride = 170
        val data = ByteBuffer.allocate(4 + rowStride * 70)
        for (y in 0 until 70) for (x in 0 until 80) data.put(4 + y * rowStride + x * 2, (x + 3*y).toByte())
        data.position(4)
        val dense = sampleSyncLuma(data, 4, 3, 64, 64, rowStride, 2, 64)
        val coarse = sampleSyncLuma(data, 4, 3, 64, 64, rowStride, 2, 32)
        assertEquals(4096, dense.size)
        assertEquals(1024, coarse.size)
        for (y in 0 until 64) for (x in 0 until 64) assertEquals(((4+x) + 3*(3+y)).toByte(), dense[y*64+x])
        assertEquals(dense[65], coarse[0])
        assertThrows(SyncProbeFailure::class.java) { sampleSyncLuma(data, 0, 0, 32, 32, rowStride, 2, 64) }
        assertThrows(IllegalArgumentException::class.java) { sampleSyncLuma(data, 60, 60, 64, 64, rowStride, 2, 64) }
        assertThrows(IllegalArgumentException::class.java) { sampleSyncLuma(data, 0, 0, 64, 64, 32, 2, 64) }
    }
}
