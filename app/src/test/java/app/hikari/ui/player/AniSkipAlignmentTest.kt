package app.hikari.ui.player

import app.hikari.catalog.SkipMark
import app.hikari.catalog.SkipShift
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.*
import org.junit.Test

class AniSkipAlignmentTest {
    private val video = Video("https://cdn.example/episode", "Original")
    private val pb = Playback(11, 42, video, emptyMap(), 750, 0, 0)
    private val op = SkipMark(ChapterType.Opening, 30.0, 120.0, 1_400.0)

    @Test fun closerMixedOpDoesNotHideTheRealOpening() {
        val mixed = SkipMark(ChapterType.MixedOp, 340.0, 400.0, 1_410.0)
        val marks = pb.syncOpenings(listOf(mixed, op), 1_410_000, SkipShift())
        assertEquals(ChapterType.Opening, marks.single().type)
        assertEquals(40.0, marks.single().start, 0.0001)
        val scene = IncluderSync.scenes(900_000, 1_410_000, emptyList(), aniSkip = marks).first()
        assertTrue(scene.aniSkipOpening)
        assertEquals(85_000L - IncluderSync.WINDOW_MS / 2, scene.startMs)
    }

    @Test fun changingPictureReprojectsOpeningAndIgnoresTheOldProvidersCorrection() {
        val original = IncluderChoice(1, "A", "", "One", "A", "a", 720, video, original = true)
        val other = IncluderChoice(2, "B", "series", "Two", "B", "b", 1080,
            Video("https://other.example/movie", "Other"))
        fun stream(c: IncluderChoice) = IncluderStream(c, c.video, emptyMap(), null, null)
        val shifted = SkipShift(lead = 70.0)
        val originalVideo = pb.copy(mix = IncluderMix(stream(other), stream(original), true))
        val newVideo = pb.copy(mix = IncluderMix(stream(original), stream(other), true))
        assertEquals(100.0, originalVideo.syncOpenings(listOf(op), 1_410_000, shifted).single().start, 0.001)
        assertEquals(40.0, newVideo.syncOpenings(listOf(op), 1_410_000, shifted).single().start, 0.001)
        assertTrue(newVideo.syncOpenings(listOf(op), 2_500_000, shifted).isEmpty())
    }

    @Test fun invalidMarksNonOpeningsAndUnknownDurationCannotBecomeTrusted() {
        val invalid = listOf(op.copy(type = ChapterType.MixedOp), op.copy(type = ChapterType.Ending),
            op.copy(type = ChapterType.Recap), op.copy(start = Double.NaN), op.copy(start = -10.0),
            op.copy(end = Double.POSITIVE_INFINITY), op.copy(episodeLength = Double.NaN))
        assertTrue(pb.syncOpenings(invalid, 1_400_000, SkipShift()).isEmpty())
        assertTrue(pb.syncOpenings(listOf(op), 0, SkipShift()).isEmpty())
    }
}
