package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import org.junit.Assert.*
import org.junit.Test

class SyncScenesTest {
    private val recap = TimeStamp(0.0, 40.0, "recap", ChapterType.Recap)
    private val op = TimeStamp(46.0, 130.0, "op", ChapterType.Opening)
    private val ed = TimeStamp(1240.0, 1410.0, "ed", ChapterType.Ending)
    private val width = IncluderSync.WINDOW_MS

    @Test fun currentStoryFirstAndVerifiedOpeningAvailableWithoutCheckingCredits() {
        val scenes = IncluderSync.syncScenes(333_000, 1_420_000, listOf(recap, ed), listOf(op))
        assertEquals(327_000L, scenes.first().startMs)
        assertTrue(scenes[1].aniSkipOpening)
        assertTrue(scenes[1].isOpening)
        val story = scenes.filterNot { it.isOpening }
        assertTrue(story.size >= 2)
        assertTrue(story.all { it.startMs >= 130_000 && it.startMs + width <= 1_240_000 })
        assertTrue(story.zipWithNext().all { (a, b) ->
            kotlin.math.abs(a.startMs - b.startMs) >= IncluderHybridSync.MIN_SCENE_GAP_MS
        })
    }

    @Test fun sourceOpNeverCountsAsStoryAndWaitingInsideItStillPicksActualStory() {
        val mixed = op.copy(type = ChapterType.MixedOp, name = "Опенинг AniSkip")
        val scenes = IncluderSync.syncScenes(89_000, 1_420_000, listOf(recap, mixed, ed))
        assertEquals(130_000L, scenes.first().startMs)
        val opening = scenes.single { it.isOpening }
        assertFalse(opening.aniSkipOpening)
        assertEquals(79_000L, opening.startMs)
        assertTrue(scenes.filterNot { it.isOpening }.all { it.startMs >= 130_000 })
    }

    @Test fun doesNotInventAnEndForUnknownDurationOrChooseTheRecap() {
        val scenes = IncluderSync.syncScenes(11_000, -1, listOf(recap))
        assertEquals(listOf(40_000L), scenes.map { it.startMs })
        assertEquals(listOf(0L), IncluderSync.syncScenes(6_900, 12_500, emptyList()).map { it.startMs })
    }

    @Test fun malformedMarksDoNotHideStoryAndLatePlayheadAvoidsEnding() {
        val malformed = op.copy(start = Double.NaN)
        val scenes = IncluderSync.syncScenes(1_399_000, 1_420_000, listOf(ed, malformed), listOf(malformed))
        assertEquals(1_222_000L, scenes.first().startMs)
        assertTrue(scenes.none { it.isOpening })
        assertTrue(scenes.all { it.startMs + width <= 1_240_000 })
    }

    @Test fun unmarkedEndingCannotConfirmTheSharedOpening() {
        val duration = 1_420_000L
        val scenes = IncluderSync.syncScenes(1_378_000, duration, emptyList(), listOf(op))
        assertTrue(scenes.any { it.isOpening })
        assertTrue(scenes.filterNot { it.isOpening }.all { it.startMs + width <= duration - 90_000L })
    }

    @Test fun overlappingRecapAndOpeningNeverLeaveAFakeGap() {
        val scenes = IncluderSync.syncScenes(65_000, 150_000,
            listOf(recap.copy(end = 85.0), ed.copy(start = 118.0, end = 150.0)), listOf(op.copy(end = 100.0)))
        assertTrue(scenes.all { it.isOpening || (it.startMs >= 100_000 && it.startMs + width <= 118_000) })
        assertEquals(100_000L, scenes.first().startMs)
    }
}
