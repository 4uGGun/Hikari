package app.hikari.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsClipTest {
    private val marks = listOf(
        TimeStamp(0.0, 90.0, "Опенинг", ChapterType.Opening),
        TimeStamp(1_300.0, 1_420.0, "Эндинг", ChapterType.Ending),
    )

    @Test
    fun `clip stays inside the episode and requested duration`() {
        val clip = ShortsClipPicker.pick(1_440_000, marks, random = Random(1))
        assertNotNull(clip)
        clip!!
        assertTrue(clip.startMs >= 15_000)
        assertTrue(clip.endMs <= 1_440_000)
        assertEquals(ShortsClipPicker.DEFAULT_CLIP_MS, clip.durationMs)
        assertFalse(clip.startMs < 90_000 && clip.endMs > 0)
        assertFalse(clip.startMs < 1_420_000 && clip.endMs > 1_300_000)
    }

    @Test
    fun `all available windows are sampled outside skippable marks`() {
        repeat(32) { seed ->
            val clip = ShortsClipPicker.pick(1_440_000, marks, random = Random(seed))
            assertNotNull(clip)
            clip!!
            assertTrue(clip.endMs <= 90_000 || clip.startMs >= 90_000)
            assertTrue(clip.endMs <= 1_300_000 || clip.startMs >= 1_420_000)
        }
    }

    @Test
    fun `short episode reduces edge margins instead of overflowing`() {
        val clip = ShortsClipPicker.pick(40_000, clipDurationMs = 25_000, random = Random(2))
        assertNotNull(clip)
        clip!!
        assertEquals(25_000, clip.durationMs)
        assertTrue(clip.startMs >= 0)
        assertTrue(clip.endMs <= 40_000)
    }

    @Test
    fun clip_duration_is_capped_at_five_minutes() {
        val clip = ShortsClipPicker.pick(600_000, clipDurationMs = 500_000, random = Random(4))

        assertNotNull(clip)
        assertEquals(300_000L, clip?.durationMs)
        assertEquals(ShortsClipPicker.MAX_CLIP_MS, clip?.durationMs)
    }

    @Test
    fun length_presets_cover_short_regular_medium_and_five_minute_clips() {
        assertEquals(listOf(30, 60, 120, 300), ShortsLengthPreset.entries.map { it.seconds })
        assertEquals(ShortsLengthPreset.LONG, ShortsLengthPreset.fromSeconds(300))
        assertEquals(ShortsLengthPreset.REGULAR, ShortsLengthPreset.fromSeconds(61))
    }

    @Test
    fun `episode with no usable content returns null`() {
        val onlyIntro = listOf(TimeStamp(0.0, 120.0, "Опенинг", ChapterType.Opening))
        assertNull(ShortsClipPicker.pick(120_000, onlyIntro, edgeMarginMs = 0))
    }

    @Test
    fun `recap and mixed opening are excluded`() {
        val clip = ShortsClipPicker.pick(90_000, listOf(
            TimeStamp(0.0, 20.0, "Пересказ", ChapterType.Recap),
            TimeStamp(60.0, 80.0, "Опенинг", ChapterType.MixedOp),
        ), clipDurationMs = 10_000, edgeMarginMs = 0, random = Random(3))
        assertNotNull(clip)
        clip!!
        assertTrue(clip.endMs <= 20_000 || clip.startMs >= 20_000)
        assertTrue(clip.endMs <= 60_000 || clip.startMs >= 80_000)
    }
}
