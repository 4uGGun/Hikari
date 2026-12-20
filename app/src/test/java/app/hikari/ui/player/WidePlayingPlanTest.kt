package app.hikari.ui.player

import org.junit.Assert.*
import org.junit.Test

class WidePlayingPlanTest {
    private val w = WidePlayingPlan

    @Test fun signedFortySecondsDoesNotDependOnOverlappingTheOriginalWindow() {
        val p = w.build(5_000, 1_420_000, 1_424_000)!!
        assertEquals(2, p.scenes.size)
        assertEquals(-60_000L, p.minCandidateMs)
        assertEquals(60_000L, p.maxCandidateMs)
        for (lag in listOf(-60_000L, -40_000L, -4_010L, -37L, 0L, 4_010L, 40_000L, 60_000L)) {
            val dense = w.refine(p, lag)!!
            for ((s, fine) in p.scenes.zip(dense)) {
                val coreStart = s.picture.startMs + lag
                val coreEnd = s.picture.endExclusiveMs + lag
                if (kotlin.math.abs(lag) >= 40_000)
                    assertTrue(coreEnd <= s.picture.startMs || coreStart >= s.picture.endExclusiveMs)
                assertTrue(s.donorCoarse.startMs <= coreStart && coreEnd <= s.donorCoarse.endExclusiveMs)
                assertEquals(s.picture, fine.picture)
                assertEquals(coreStart - w.PAD_MS, fine.donor.startMs)
                assertEquals(coreEnd + w.PAD_MS, fine.donor.endExclusiveMs)
                assertTrue(fine.donor.lengthMs < s.donorCoarse.lengthMs)
            }
        }
        // Duration difference is neither the offset nor a bound on the search.
        assertNotNull(w.refine(p, -40_000))
        assertNotNull(w.refine(p, 40_000))
        assertNull(w.refine(p, -60_001))
        assertNull(w.refine(p, 60_001))
        assertNull(w.refine(p, Long.MIN_VALUE))
        assertNull(w.refine(p, Long.MAX_VALUE))
    }

    @Test fun exactTimelineEdgesOnlyClipPaddingNotTheShiftOrItsCore() {
        // Exactly enough shared footage for two complete windows, independent even after padding,
        // for either sign of 40 s. Hold the candidate range to the shorter DONOR duration.
        val donor = 128_400L
        val p = w.build(64_200, 400_000, donor)!!
        assertEquals(listOf(40_000L, 70_400L), p.scenes.map { it.picture.startMs })
        assertEquals(-40_000L, p.minCandidateMs)
        assertEquals(40_000L, p.maxCandidateMs)
        assertEquals(0L, w.refine(p, -40_000)!!.first().donor.startMs)
        assertEquals(donor, w.refine(p, 40_000)!!.last().donor.endExclusiveMs)
        assertNull(w.refine(p, -40_001))
        assertNull(w.refine(p, 40_001))
        for (s in p.scenes) {
            assertTrue(s.donorCoarse.startMs >= 0)
            assertTrue(s.donorCoarse.endExclusiveMs <= donor)
        }
    }

    @Test fun invalidMissingDurationAndTooLittleIndependentFootageAreNotPlans() {
        for (bad in listOf(0L, -1L, Long.MIN_VALUE + 1, Long.MAX_VALUE)) {
            assertNull(w.build(0, bad, 800_000))
            assertNull(w.build(0, 800_000, bad))
        }
        assertNull(w.build(-1, 200_000, 200_000))
        assertNull(w.build(200_000, 200_000, 200_000))
        assertNull(w.build(500, 48_399, 900_000))
        assertNull(w.build(500, 900_000, 48_399))
        assertNotNull(w.build(500, 48_400, 48_400))
    }

    @Test fun everyAcceptedPlanHasCompleteIndependentWindowsOnBothClocks() {
        for (picture in listOf(48_400L, 51_000L, 80_000L, 128_400L, 168_400L, 220_000L, 480_000L, 1_420_000L)) {
            for (donor in listOf(picture, picture - 40_000, picture + 60_001, 240_501L)) {
                for (playhead in listOf(0L, picture / 2, picture - 1)) {
                    val p = w.build(playhead, picture, donor) ?: continue
                    assertEquals(2, p.scenes.size)
                    assertTrue(p.minCandidateMs in -w.RADIUS_MS..0 && p.maxCandidateMs in 0..w.RADIUS_MS)
                    val a = p.scenes.first().picture
                    val b = p.scenes.last().picture
                    assertTrue(a.startMs >= 0 && b.endExclusiveMs <= picture)
                    assertEquals(w.WINDOW_MS, a.lengthMs)
                    assertEquals(w.WINDOW_MS, b.lengthMs)
                    assertTrue(b.startMs - a.endExclusiveMs >= 10_000 + 2 * w.PAD_MS)
                    for (shift in listOf(p.minCandidateMs, 0L, p.maxCandidateMs)) {
                        val fine = w.refine(p, shift)!!
                        assertTrue(fine[1].donor.startMs - fine[0].donor.endExclusiveMs >= 10_000)
                        for ((f, s) in fine.zip(p.scenes)) {
                            val coreStart = f.picture.startMs + shift
                            val coreEnd = f.picture.endExclusiveMs + shift
                            assertTrue(f.donor.startMs in 0..coreStart && f.donor.endExclusiveMs in coreEnd..donor)
                            assertTrue(s.donorCoarse.startMs <= coreStart && coreEnd <= s.donorCoarse.endExclusiveMs)
                        }
                    }
                }
            }
        }
    }

    @Test fun boundedDecodeJobsCoverCoarseCorridorsExactlyEvenOffGrid() {
        val p = w.build(652_973, 1_420_000, 1_424_000)!!
        var coarseJobs = 0
        var fineJobs = 0
        var plannedSamples = 0L
        for (s in p.scenes) {
            for (span in listOf(s.picture, s.donorCoarse)) {
                val jobs = span.chunks(40_000, w.COARSE_STEP_MS)
                assertEquals(span.startMs, jobs.first().startMs)
                assertEquals(span.endExclusiveMs, jobs.last().endExclusiveMs)
                assertTrue(jobs.all { it.lengthMs in 1_000..40_000 })
                assertTrue(jobs.zipWithNext().all { (a, b) ->
                    a.endExclusiveMs == b.startMs && (b.startMs - span.startMs) % w.COARSE_STEP_MS == 0L
                })
                val bins = jobs.sumOf { (it.lengthMs - 1) / w.COARSE_STEP_MS + 1 }
                assertEquals((span.lengthMs - 1) / w.COARSE_STEP_MS + 1, bins)
                coarseJobs += jobs.size
                plannedSamples += bins
            }
        }
        for (s in w.refine(p, -40_000)!!) {
            for (span in listOf(s.picture, s.donor)) {
                fineJobs += span.chunks(24_000, w.FINE_STEP_MS).size
                plannedSamples += (span.lengthMs - 1) / w.FINE_STEP_MS + 1
            }
        }
        assertEquals(10, coarseJobs)
        assertEquals(4, fineJobs)
        assertEquals(1_548L, plannedSamples)
        val offByOne = WidePlayingPlan.Span(75_003, 115_004).chunks(40_000, 400)
        assertEquals(2, offByOne.size)
        assertTrue(offByOne.all { it.lengthMs > 19_000 })
        assertEquals(40_001L, offByOne.sumOf { it.lengthMs })
    }

    @Test fun coarseOverlapKeepsTheOriginalClockAndTheFourReadBudget() {
        for (len in listOf(39_999L, 40_000L, 40_001L, 78_800L, 78_801L, 118_003L, 137_999L, 138_000L)) {
            val corridor = WidePlayingPlan.Span(75_003, 75_003 + len)
            val chunks = corridor.coarseDonorChunks()
            assertTrue(chunks.size in 1..4)
            assertEquals(corridor.startMs, chunks.first().startMs)
            assertEquals(corridor.endExclusiveMs, chunks.last().endExclusiveMs)
            assertEquals(chunks.size, chunks.distinct().size)
            assertTrue(chunks.all { it.lengthMs in 1_000L..40_000L })
            for ((a, b) in chunks.zipWithNext()) {
                assertTrue(a.startMs < b.startMs && a.endExclusiveMs < b.endExclusiveMs)
                assertEquals(1_200L, a.endExclusiveMs - b.startMs)
                assertEquals(0L, (b.startMs - corridor.startMs) % 400L)
            }
            if (len == 138_000L) assertEquals(4, chunks.size)
        }
    }

    private val corridor = WidePlayingPlan.Span(10_037L, 148_037L)
    private val parts = corridor.coarseDonorChunks()
    private fun capture(part: WidePlayingPlan.Span): List<VideoFrame> =
        (part.startMs until part.endExclusiveMs step 400L).map { q ->
            VideoFrame(q + 17, ByteArray(1_024) { (q / 400 % 251).toByte() }, requestedTimeMs = q)
        }

    @Test fun overlapRepairsIncompleteFragmentEdgesWithoutSynthesizingFrames() {
        val raw = parts.mapIndexed { i, part ->
            val rows = capture(part)
            rows.drop(if (i == 0) 0 else 1).dropLast(if (i == parts.lastIndex) 0 else 1)
        }
        val frames = w.mergeCoarseDonorFrames(corridor, parts, raw)!!
        assertEquals(345, frames.size)
        assertTrue(frames.zipWithNext().all { (a, b) -> b.timeMs - a.timeMs == 400L })
        assertTrue(frames.all { it.timeMs == it.requestedTimeMs!! + 17 && raw.any { rr -> rr.any { f -> f === it } } })
    }

    @Test fun smallIsolatedIntraDecodeHolesRemainRealAndLargeOrRepeatedHolesFail() {
        val original = parts.map(::capture)
        fun removeSlots(vararg slots: Int): List<List<VideoFrame>> = original.map { rr ->
            rr.filterNot { ((it.requestedTimeMs!! - corridor.startMs) / 400).toInt() in slots }
        }
        val merged = w.mergeCoarseDonorFrames(corridor, parts, removeSlots(12, 19))!!
        assertEquals(343, merged.size)
        assertEquals(2, merged.zipWithNext().count { (a, b) -> b.timeMs - a.timeMs == 800L })
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, removeSlots(10, 11)))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, removeSlots(10, 12)))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, removeSlots(10, 17, 26)))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, removeSlots(0, 1)))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, removeSlots(343, 344)))
    }

    @Test fun independentUnbridgedSeamIsNotMistakenForAnIsolatedMissingObservation() {
        val seam = parts[1].startMs + 400L
        val raw = parts.mapIndexed { i, part -> capture(part).filter { row ->
            when (i) {
                0 -> row.requestedTimeMs!! < seam
                1 -> row.requestedTimeMs!! > seam
                else -> true
            }
        } }
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, raw))
        val repaired = raw.toMutableList()
        repaired[1] = capture(parts[1]).filterNot { it.requestedTimeMs == seam }
        val merged = w.mergeCoarseDonorFrames(corridor, parts, repaired)!!
        assertEquals(344, merged.size)
        assertEquals(1, merged.zipWithNext().count { (a, b) -> b.timeMs - a.timeMs == 800L })
    }

    @Test fun overlapDoesNotLaunderBadClockOrCorruptRowsByTakingTheOtherChunk() {
        val rows = parts.map(::capture)
        fun check(bad: VideoFrame) {
            val partsWithBadRow = rows.toMutableList()
            partsWithBadRow[1] = listOf(bad) + rows[1].drop(1)
            assertNull(w.mergeCoarseDonorFrames(corridor, parts, partsWithBadRow))
        }
        val shared = rows[1].first()
        check(shared.copy(requestedTimeMs = null))
        check(shared.copy(requestedTimeMs = shared.requestedTimeMs!! + 1))
        check(shared.copy(timeMs = shared.timeMs + 200))
        check(shared.copy(width = 64))
        check(shared.copy(luma = byteArrayOf()))
        check(shared.copy(luma = ByteArray(1_024) { -1 }))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, rows.mapIndexed { i, rr -> if (i == 0) rr.reversed() else rr }))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts, rows.dropLast(1)))
        assertNull(w.mergeCoarseDonorFrames(corridor, parts.reversed(), rows.reversed()))
    }

    @Test fun overlappingReadsWithVfrSelectAnObservedTimestampNotASlotOrAverage() {
        val raw = parts.map(::capture).toMutableList()
        val q = parts[1].startMs
        val closer = raw[1].first().copy(timeMs = q + 8)
        raw[1] = listOf(closer) + raw[1].drop(1)
        val frames = w.mergeCoarseDonorFrames(corridor, parts, raw)!!
        assertSame(closer, frames.single { it.requestedTimeMs == q })
        assertTrue(frames.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
    }

}
