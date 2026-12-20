package app.hikari.ui.player

import org.junit.Assert.*
import org.junit.Test

class SingleWidePlanGeometryTest {
    @Test fun oneLogicalReadRetainsTheFullSignedBodyWindow() {
        for (now in listOf(0L, 300_013L, 777_777L, 1_319_999L)) {
            val p = requireNotNull(WidePlayingPlan.buildSingle(now, 1_320_000L, 1_125_000L))
            assertEquals(39_200L, p.picture.lengthMs)
            assertEquals(159_200L, p.donorCoarse.lengthMs)
            assertEquals(-60_000L, p.minCandidateMs)
            assertEquals(60_000L, p.maxCandidateMs)
            assertEquals(p.picture.startMs - 60_000L, p.donorCoarse.startMs)
            assertEquals(p.picture.endExclusiveMs + 60_000L, p.donorCoarse.endExclusiveMs)
            assertTrue(p.donorCoarse.startMs >= 150_000L)
            assertTrue(p.donorCoarse.endExclusiveMs <= 1_125_000L - 90_000L)
            assertTrue(p.picture.endExclusiveMs <= 1_320_000L - 90_000L)
            assertEquals(4, p.picturePieces.size)
            assertEquals(5, p.donorPieces.size)
            for ((whole, parts, cap) in listOf(
                Triple(p.picture, p.picturePieces, 10_800L),
                Triple(p.donorCoarse, p.donorPieces, 40_000L),
            )) {
                assertEquals(whole.startMs, parts.first().startMs)
                assertEquals(whole.endExclusiveMs, parts.last().endExclusiveMs)
                assertTrue(parts.all { it.lengthMs <= cap && (it.startMs - whole.startMs) % 400L == 0L })
                assertTrue(parts.zipWithNext().all { (a,b) -> a.endExclusiveMs - b.startMs == 1_200L })
            }
        }
        assertNull(WidePlayingPlan.buildSingle(50_000L, 380_000L, 380_000L))
        assertNull(WidePlayingPlan.buildSingle(1_320_000L, 1_320_000L, 1_320_000L))
    }

    private fun rows(parts: List<WidePlayingPlan.Span>) = parts.map { part ->
        (part.startMs until part.endExclusiveMs step 400L).map { q ->
            VideoFrame(q + 17L, ByteArray(1024), requestedTimeMs = q)
        }
    }

    @Test fun onlyExperimentalMergerAcceptsThisLargerCorridorAndNeverInventsPts() {
        val p = requireNotNull(WidePlayingPlan.buildSingle(300_013L, 1_320_000L, 1_320_000L))
        val picture = p.picturePieces
        val donor = p.donorPieces
        val pictureFrames = requireNotNull(WidePlayingPlan.mergeSinglePassFrames(p.picture, picture, rows(picture)))
        val donorFrames = requireNotNull(WidePlayingPlan.mergeSinglePassFrames(p.donorCoarse, donor, rows(donor)))
        assertEquals(98, pictureFrames.size)
        assertEquals(398, donorFrames.size)
        assertTrue((pictureFrames + donorFrames).all { it.timeMs == it.requestedTimeMs!! + 17L })
        assertNull(WidePlayingPlan.mergeCoarseDonorFrames(p.donorCoarse, donor, rows(donor)))
        val broken = rows(donor).mapIndexed { i, part -> if (i == 1) part.drop(8) else part }
        assertNull(WidePlayingPlan.mergeSinglePassFrames(p.donorCoarse, donor, broken))
        assertNull(WidePlayingPlan.mergeSinglePassFrames(p.picture, picture.reversed(), rows(picture.reversed())))
    }
}
