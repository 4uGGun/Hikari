package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

class CpuFrameCaptureTest {
    @Test fun clippingAndRendererOffsetsAreEachAppliedOnce() {
        assertEquals(5_020_000L, cpuAbsolutePtsUs(100_020_000, 95_000_000, -5_000_000, 5_000))
        assertEquals(42_000L, cpuAbsolutePtsUs(100_102_000, 100_000_000, -60_000, 0))
        assertNull(cpuAbsolutePtsUs(200L, C.TIME_UNSET, 0, 0))
        assertNull(cpuAbsolutePtsUs(Long.MAX_VALUE, -22L, 0, 0))
    }

    @Test fun sparsePrerollChangesDecodeSeekButNeverEvidencePtsOrCoverage() {
        val wanted = 408_798L
        val plan = SyncFrameCapturePlan.shadowSparse(35_200)
        val seek = plan.decodeStartMs(wanted, 4_000)
        assertEquals(404_798L, seek)
        val clip = FrameClip(seek)
        val samples = CpuFrameSampling(wanted, plan, false)
        val offsetUs = 100_000_000L
        fun pts(stamp: Long) = checkNotNull(cpuAbsolutePtsUs(
            stamp, offsetUs, -clip.originMs * 1_000L, clip.originMs))
        samples.offer(pts(504_810_000L)) { error("Preroll is not evidence") }
        samples.offer(pts(508_797_999L)) { error("One microsecond outside the window") }
        samples.offer(pts(508_827_000L)) { ByteArray(1024) }
        assertEquals(404_810_000L, checkNotNull(samples.firstDecodedPtsUs))
        assertEquals(408_827L, samples.frames().single().timeMs)
        assertEquals(wanted, samples.frames().single().requestedTimeMs)
        samples.offer((wanted + plan.windowMs) * 1_000L) { error("Original end remains exclusive") }
        assertEquals(1, samples.frames().size)
        val late = CpuFrameSampling(wanted, plan, false)
        // If the seek still lands at the old keyframe, the real hole must remain visible.
        late.offer(411_211_000L) { ByteArray(1024) }
        assertEquals(411_211L, late.frames().single().timeMs)
        assertEquals(1_591L, late.frames().single().timeMs - 409_620L)
    }

    @Test fun missingAndDuplicateFramesNeverVote() {
        val targets = CpuFrameTargets(5_000, SyncFrameCapturePlan(windowMs = 4_000, stepMs = 1_000))
        var reads = 0
        listOf(-1L, 4_990_000L, 5_023_000L, 5_023_000L, 5_999_000L, 6_213_000L, 7_033_000L, 8_008_000L)
            .forEach { pts -> targets.offer(pts) { reads++; ByteArray(1024) } }
        assertTrue(targets.complete)
        assertEquals(3, reads)
        assertEquals(listOf(5023L, 7033L, 8008L), targets.frames().map { it.timeMs })
        assertEquals(listOf(5000L, 7000L, 8000L), targets.frames().map { it.requestedTimeMs })
    }

    @Test fun sparseMissUsesOnlyDecodedReserveAndPostStillWinsWhenAvailable() {
        val samples = CpuFrameSampling(5_000, SyncFrameCapturePlan.shadowSparse(1_600), false)
        val before = ByteArray(1024) { 37 }
        val post = ByteArray(1024) { 81 }
        samples.offer(4_999_999) { error("Preroll") }
        samples.offer(5_010_000) { post }
        samples.offer(5_249_999) { error("More than 150ms before requested target") }
        samples.offer(5_257_000) { ByteArray(1024) }
        samples.offer(5_370_500) { before }
        samples.offer(5_370_500) { error("Duplicate output") }
        assertEquals(listOf(5_010L), samples.frames().map { it.timeMs }) // not yet evidence
        samples.offer(5_551_000) { error("Neither a post nor a reserve for the next target") }
        samples.offer(5_772_000) { ByteArray(1024) }
        samples.offer(5_950_000) { post } // The inclusive +150ms post wins.
        samples.offer(6_050_000) { before } // The inclusive -150ms reserve for 6200.
        samples.offer(6_600_000) { error("End is exclusive") }
        val rows = samples.frames()
        assertTrue(samples.complete)
        assertEquals(listOf(5_000L, 5_400L, 5_800L, 6_200L), rows.map { it.requestedTimeMs })
        assertEquals(listOf(5_010L, 5_370L, 5_950L, 6_050L), rows.map { it.timeMs })
        assertSame(before, rows[1].luma)
        assertSame(post, rows[2].luma)
        assertSame(before, rows[3].luma)
    }

    @Test fun sparseActualEosCommitsReserveOnceButAnIncompleteReadDoesNot() {
        val samples = CpuFrameSampling(5_000, SyncFrameCapturePlan.shadowSparse(1_200), false)
        samples.offer(5_010_000) { ByteArray(1024) }
        samples.offer(5_370_000) { ByteArray(1024) }
        assertEquals(listOf(5_010L), samples.frames().map { it.timeMs })
        assertEquals(listOf(5_010L, 5_370L), samples.endOfStream().map { it.timeMs })
        assertEquals(listOf(5_000L, 5_400L), samples.endOfStream().map { it.requestedTimeMs })
        assertTrue(samples.complete)
    }

    @Test fun sparseDecoderRefusesAResetInsteadOfGluingTwoClockEpochs() {
        val samples = CpuFrameSampling(5_000L, SyncFrameCapturePlan.shadowSparse(1_600L), false)
        val luma = ByteArray(1024)
        samples.offer(5_012_000L) { luma }
        samples.offer(5_412_000L) { luma }
        samples.offer(5_370_000L) { error("A small reorder cannot vote.") }
        samples.offer(5_412_000L) { error("A duplicate output cannot vote.") }
        val error = assertThrows(SyncProbeFailure::class.java) {
            samples.offer(5_075_000L) { error("A decoded clock reset cannot vote.") }
        }
        assertEquals(SyncProbeIssue.NOT_SEEKABLE, error.issue)
        assertEquals(listOf(5_012L, 5_412L), samples.frames().map { it.timeMs })
    }

    @Test fun sequentialClockMovesOnlyBehindActuallyDecodedFrames() {
        val clock = SequentialFrameClock()
        val origin = 100_000_000L // renderer clock already contains its stream offset
        assertFalse(clock.ready)
        clock.reset(origin)
        clock.decoded(origin - 1L) // true decode preroll
        assertFalse(clock.ready)
        assertEquals(origin, clock.getPositionUs())
        clock.decoded(origin)
        assertTrue(clock.ready)
        assertEquals(origin, clock.getPositionUs())
        clock.decoded(origin + 1_000_000L)
        assertEquals(origin + 600_000L, clock.getPositionUs())
        clock.decoded(origin + 910_000L) // codec reorder doesn't rewind the clock.
        assertEquals(origin + 600_000L, clock.getPositionUs())
        clock.reset(origin + 55_000_000L) // rejects a previous decoder generation.
        assertFalse(clock.ready)
        assertEquals(origin + 55_000_000L, clock.getPositionUs())
    }

    @Test fun sequentialDonorHasAllActualSlotsAndRejectsAHoleOrRegressedPts() {
        val span = WidePlayingPlan.Span(150_000L, 150_000L + WidePlayingPlan.FAST_DONOR_CORRIDOR_MS)
        val cfg = SyncFrameCapturePlan.sequentialFastDonor(span.lengthMs)
        val samples = CpuFrameSampling(span.startMs, cfg, false)
        val held = ByteArray(1024)
        val seek = cfg.decodeStartMs(span.startMs, 4_000)
        for (at in seek until span.endExclusiveMs step 40L) {
            samples.offer((at + 11L) * 1_000L) { held }
        }
        val frames = samples.endOfStream()
        val kept = checkNotNull(WidePlayingPlan.singleFastDonorFrames(span, frames))
        assertEquals(327, kept.size)
        assertEquals(150_011L, kept.first().timeMs)
        assertEquals(span.startMs + 326 * 400L + 11L, kept.last().timeMs)
        assertEquals((span.startMs until span.endExclusiveMs step 400L).toList(), kept.map { it.requestedTimeMs })
        assertNull(WidePlayingPlan.singleFastDonorFrames(span, frames.take(100)))
        assertNull(WidePlayingPlan.singleFastDonorFrames(span, frames.filterIndexed { i,_ -> i !in 49..51 }))
        assertNull(WidePlayingPlan.singleFastDonorFrames(span, frames.toMutableList().apply {
            this[50] = this[50].copy(timeMs = this[49].timeMs)
        }))
    }

    @Test fun knownHlsHeightMustBeProvedByTheActualDecoderFormat() {
        assertTrue(matchesCaptureHeight(720, 720))
        assertTrue(matchesCaptureHeight(480, null))
        assertTrue(matchesCaptureHeight(Format.NO_VALUE, 720)) // only before preparing
        assertFalse(matchesCaptureHeight(1080, 720))
        assertFalse(matchesCaptureHeight(Format.NO_VALUE, 720, preparing = false))
        assertFalse(matchesCaptureHeight(480, 720, preparing = false))
    }

    @Test fun allOtherModesKeepPostOnlySelection() {
        for (plan in listOf(SyncFrameCapturePlan(), SyncFrameCapturePlan.shadowFine(), SyncFrameCapturePlan.shadowDense())) {
            val samples = CpuFrameSampling(5_000, plan, false)
            samples.offer(5_000_000) { ByteArray(1024) }
            val q = 5_000L + plan.stepMs
            samples.offer((q - 30L) * 1_000L) { error("Not SPARSE") }
            assertEquals(listOf(5_000L), samples.endOfStream().map { it.timeMs })
        }
    }

    @Test fun coarseOpeningReusesPixelsForAnIndependentDenseCadence() {
        val plan = SyncFrameCapturePlan(windowMs = 20_000, stepMs = COARSE_SYNC_FRAME_STEP_MS)
        val samples = CpuFrameSampling(0, plan, retainDetails = true)
        var reads = 0
        for (frame in 0L..480L) {
            if (samples.complete) break
            samples.offer(frame * 41_667L) { reads++; ByteArray(1024) }
        }
        val coarse = samples.frames()
        val dense = checkNotNull(samples.openingDetails())
        assertEquals(20, coarse.size)
        assertEquals(191, dense.size)
        assertEquals(dense.size, reads)
        assertTrue(dense.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        assertTrue(dense.all { it.timeMs in 0..19_100L })
        assertEquals(100L, dense[1].requestedTimeMs)
        assertEquals(125L, dense[1].timeMs)
        assertSame(coarse[1].luma, dense[10].luma)
        assertNull(CpuFrameSampling(1000, plan, retainDetails = true).openingDetails())
        assertNull(CpuFrameSampling(0, plan, retainDetails = false).openingDetails())
        assertNull(CpuFrameSampling(0, SyncFrameCapturePlan(), retainDetails = true).openingDetails())
    }

    @Test fun extendedOpeningKeepsFineSamplesToTheEndOfSecondForty() {
        val plan = SyncFrameCapturePlan(windowMs = 40_000, stepMs = 1_000, timeoutMs = 7_500)
        val samples = CpuFrameSampling(0, plan, retainDetails = true)
        assertTrue(plan.canStartAt(0))
        assertFalse(plan.canStartAt(1))
        for (frame in 0L..399L) {
            samples.offer(frame * 100_000L) { ByteArray(1024) }
            if (frame == 390L) assertFalse(samples.complete)
        }
        assertTrue(samples.complete)
        assertEquals(40, samples.frames().size)
        val dense = checkNotNull(samples.openingDetails())
        assertEquals(400, dense.size)
        assertEquals(39_900L, dense.last().timeMs)
    }

    @Test fun lateOpeningKeepsAbsoluteDensePtsAndRejectsFramesAtOrPastTwoMinutes() {
        val plan = SyncFrameCapturePlan(windowMs = 40_000, stepMs = 1_000, timeoutMs = 7_500, lateOpening = true)
        for (start in listOf(OPENING_LATE_FIRST_MS, OPENING_LATE_SECOND_MS)) {
            val samples = CpuFrameSampling(start, plan, retainDetails = true)
            samples.offer(start * 1_000L - 500L) { error("Keyframe preroll must not count") }
            for (frame in 0L..398L) {
                val expectedUs = (start + frame * 100L) * 1_000L + 23_000L
                val streamOffsetUs = 5_000_000L
                val actualUs = cpuAbsolutePtsUs(expectedUs + streamOffsetUs, streamOffsetUs, -start * 1_000L, start)
                assertEquals(expectedUs, actualUs)
                samples.offer(checkNotNull(actualUs)) { ByteArray(1024) }
            }
            assertFalse(samples.complete)
            samples.offer((start + 40_000L) * 1_000L) { error("End is exclusive") }
            assertTrue(samples.complete)
            val dense = checkNotNull(samples.openingDetails())
            assertEquals(399, dense.size)
            assertEquals(start + 23L, dense.first().timeMs)
            assertEquals(start + 39_800L, dense.last().requestedTimeMs)
            assertEquals(start + 39_823L, dense.last().timeMs)
            assertEquals(40, samples.frames().size)
            assertSame(samples.frames()[1].luma, dense[10].luma)
        }
    }

    @Test fun explicitlyPlannedOffsetKeepsDenseCpuPtsInItsOwnFortySecondWindow() {
        val start = 1_307_423L
        val plan = SyncFrameCapturePlan(
            windowMs = 40_000, stepMs = 1_000, timeoutMs = 7_500, lateOpening = true, lateStartMs = start,
        )
        val samples = CpuFrameSampling(start, plan, retainDetails = true)
        samples.offer(start * 1_000L - 1L) { error("An older keyframe cannot vote") }
        for (frame in 0L..398L) samples.offer((start + frame * 100L + 17L) * 1_000L) { ByteArray(1024) }
        samples.offer((start + 40_000L) * 1_000L) { error("The clip has ended") }

        val dense = checkNotNull(samples.openingDetails())
        assertTrue(samples.complete)
        assertEquals(399, dense.size)
        assertEquals(start, dense.first().requestedTimeMs)
        assertEquals(start + 17L, dense.first().timeMs)
        assertEquals(start + 39_817L, dense.last().timeMs)
    }

    @Test fun onlyReadCapsAllowAnAlreadyVerifiedPrefix() {
        assertTrue(usableCpuFramePrefix(SyncProbeIssue.BUDGET, 4))
        assertTrue(usableCpuFramePrefix(SyncProbeIssue.TIMEOUT, 9))
        assertFalse(usableCpuFramePrefix(SyncProbeIssue.BUDGET, 3))
        assertFalse(usableCpuFramePrefix(SyncProbeIssue.SEEK_RANGE, 20))
        assertFalse(usableCpuFramePrefix(SyncProbeIssue.DECODE, 20))
        assertFalse(usableCpuFramePrefix(SyncProbeIssue.NOT_SEEKABLE, 20))
    }

    @Test fun earlyEmptySparseTransportTimeOutIsDistinctFromALocalFrameDeadline() {
        val socket = IOException("ignored", SocketTimeoutException()).syncProbeTimeoutKind()
        val interrupted = IOException("ignored", InterruptedIOException()).syncProbeTimeoutKind()
        val deadline = IOException("ignored", SyncProbeFailure(SyncProbeIssue.TIMEOUT)).syncProbeTimeoutKind()
        assertEquals(SyncProbeTimeoutKind.SOCKET, socket)
        assertEquals(SyncProbeTimeoutKind.INTERRUPTED_IO, interrupted)
        assertEquals(SyncProbeTimeoutKind.CAPTURE_DEADLINE, deadline)
        assertNull(SyncProbeFailure(SyncProbeIssue.SEEK_RANGE).syncProbeTimeoutKind())

        fun eligible(kind: SyncProbeTimeoutKind?, mode: ShadowFrameMode = ShadowFrameMode.SPARSE,
            oneTap: Boolean = true, elapsed: Long = 4_999L, remaining: Long = 21_001L,
            decoded: Boolean = false,
        ) = kind.isEarlyEmptyTransportTimeout(mode, oneTap, elapsed, remaining, decoded)
        assertTrue(eligible(socket))
        assertTrue(eligible(interrupted, elapsed = 7_999L))
        assertFalse(eligible(socket, elapsed = 8_000L))
        assertFalse(eligible(socket, remaining = 0L))
        assertFalse(eligible(socket, decoded = true))
        assertFalse(eligible(socket, mode = ShadowFrameMode.FINE))
        assertFalse(eligible(socket, oneTap = false))
        assertFalse(eligible(deadline))
        assertFalse(eligible(null))
    }

    @Test fun noRetryForNetworkOrPlainDecoderFailure() {
        assertFalse(SyncProbeFailure(SyncProbeIssue.TIMEOUT).isGlProbeFailure())
        assertFalse(SyncProbeFailure(SyncProbeIssue.DECODE).isGlProbeFailure())
    }
}
