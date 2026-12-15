package app.hikari.ui.player

import app.hikari.ui.player.IncluderHybridSync.Conflict
import app.hikari.ui.player.IncluderHybridSync.Drift
import app.hikari.ui.player.IncluderHybridSync.Insufficient
import app.hikari.ui.player.IncluderHybridSync.Modality
import app.hikari.ui.player.IncluderHybridSync.Observation
import app.hikari.ui.player.IncluderHybridSync.Offset
import app.hikari.ui.player.IncluderHybridSync.decide
import app.hikari.ui.player.IncluderHybridSync.isStrong
import app.hikari.ui.player.IncluderHybridSync.vetoes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncluderHybridSyncTest {
    private fun audio(time: Long, lag: Long) =
        Observation(Modality.AUDIO, time, lag, 0.91, 0.82, 0.55, 10)

    private fun video(time: Long, lag: Long, step: Long = 250) =
        Observation(Modality.VIDEO, time, lag, 0.92, 0.83, 0.71, step)

    @Test fun oneOpeningOrRepeatedReadsCannotConfirmAnEntireRelease() {
        val op = audio(90_000, 1_100)
        assertEquals(Insufficient, decide(emptyList()))
        assertEquals(Insufficient, decide(listOf(op)))
        assertEquals(Insufficient, decide(listOf(op, op, video(90_000, 1_000), op.copy(sceneMs = 94_000))))
        assertEquals(Insufficient, decide(listOf(op, audio(149_999, 1_100))))
        assertEquals(Offset(1_100), decide(listOf(op, audio(150_000, 1_100))))
    }

    @Test fun coarseVideoConfirmsTheSignWithoutRoundingAudioToAFrame() {
        for (lag in listOf(-1_170L, 0L, 1_170L)) {
            val coarse = lag / 500 * 500
            val samples = listOf(video(60_000, coarse, 500), audio(60_000, lag), video(840_000, coarse, 500))
            assertEquals(Offset(lag), decide(samples))
            assertEquals(Offset(lag), decide(samples.reversed()))
        }
    }

    @Test fun visualOnlyNeedsTwoPreciseIndependentWindows() {
        val coarse = listOf(video(60_000, -500), video(500_000, -500), video(940_000, -500))
        assertEquals(Insufficient, decide(coarse))
        assertEquals(Insufficient, decide(coarse + video(500_000, -490, 50)))
        assertEquals(Offset(-490), decide(coarse + listOf(video(80_000, -490, 50), video(850_000, -490, 100))))
    }

    @Test fun weightedMedianKeepsALandmarkRatherThanAveragingInVideoOrDuplicateReads() {
        val first = audio(70_000, 340)
        val middle = audio(470_000, 350)
        val last = audio(1_200_000, 360)
        val votes = List(12) { first } + listOf(middle, last, video(470_000, 500))
        assertEquals(Offset(350), decide(votes.shuffled(kotlin.random.Random(42))))
        val weaker = first.copy(confidence = 0.76, margin = 0.31, coverage = 0.51)
        assertEquals(Offset(360), decide(listOf(weaker, last)))
    }

    @Test fun weakOrAmbiguousPeaksDoNotCombineOrVetoReliableOnes() {
        val weak = listOf(
            audio(0, 900).copy(confidence = 0.65),
            video(400_000, 1_000).copy(margin = 0.10),
            audio(800_000, 900).copy(coverage = 0.20),
        )
        assertEquals(Insufficient, decide(weak))
        assertEquals(Insufficient, decide(weak + audio(300_000, -480)))
        assertEquals(Offset(-480), decide(weak + listOf(audio(300_000, -480), audio(900_000, -480))))
    }

    @Test fun malformedMeasurementsCannotBecomeVotes() {
        val ok = audio(100_000, 120)
        val broken = listOf(
            ok.copy(coverage = Double.NaN), ok.copy(margin = -0.5), ok.copy(confidence = Double.POSITIVE_INFINITY),
            ok.copy(sceneMs = -1), ok.copy(lagMs = Long.MIN_VALUE), ok.copy(lagMs = Long.MAX_VALUE),
            ok.copy(resolutionMs = 0), ok.copy(resolutionMs = 100), video(0, 10, 10_000),
        )
        assertTrue(broken.none(::isStrong))
        assertEquals(Insufficient, decide(broken + audio(500_000, 120)))
    }

    @Test fun evenOneStrongContradictionVetoesTheMajorityAndLegacyFallback() {
        val op = audio(60_000, 1_100)
        val other = listOf(audio(420_000, -650), audio(890_000, -650))
        assertEquals(Conflict, decide(other + op))
        assertEquals(Conflict, decide(other + video(420_000, 1_000, 500)))
        assertEquals(Conflict, decide(listOf(op, video(60_000, -650))))
        assertTrue(vetoes(op, -650))
        assertFalse(vetoes(video(60_000, 1_000, 500), 1_170))
        assertFalse(vetoes(op.copy(coverage = 0.01), -650))
    }

    @Test fun twoContradictoryWindowsCannotIdentifyDrift() {
        assertEquals(Conflict, decide(listOf(audio(0, 100), audio(600_000, 700))))
    }

    @Test fun signedClockDriftIsDiagnosticOnlyAndIgnoresCoarseQuantisation() {
        for (sign in listOf(1L, -1L)) {
            val timed = listOf(90_000L, 390_000L, 690_000L, 1_290_000L).flatMap { time ->
                val lag = -500 + sign * (time - 90_000) / 1_000
                listOf(video(time, lag / 250 * 250), audio(time, lag))
            }
            val result = decide(timed.reversed())
            assertTrue(result is Drift)
            assertEquals(sign * 1_000.0, (result as Drift).ppm, 0.001)
        }
    }

    @Test fun stepOrReversedDirectionIsNotALinearClock() {
        val samples = listOf(audio(0, 0), audio(300_000, 0), audio(600_000, 600), audio(900_000, 600))
        assertEquals(Conflict, decide(samples))
        assertEquals(Conflict, decide(listOf(audio(0, 0), audio(300_000, 350), audio(600_000, 0))))
    }

    @Test fun repeatedSamplesOfOneConflictCannotManufactureAThirdAnchor() {
        val a = audio(0, 0)
        val b = audio(600_000, 600)
        assertEquals(Conflict, decide(listOf(a, video(0, 0), b, b.copy(sceneMs = 601_000), b)))
    }
}
