package app.hikari.catalog

import eu.kanade.tachiyomi.animesource.model.ChapterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipAlignTest {
    // Marked on a 1420 s video.
    private val op = SkipMark(ChapterType.Opening, 90.0, 180.0, 1420.0)
    private val ed = SkipMark(ChapterType.Ending, 1300.0, 1390.0, 1420.0)

    @Test
    fun `same video - marks as they are`() {
        val r = SkipAlign.align(listOf(op, ed), 1421.0)
        assertEquals(SkipAlign.How.AS_IS, r.opening!!.how)
        assertEquals(90.0, r.stamps[0].start, 0.001)
        assertEquals(1300.0, r.stamps[1].start, 0.001)
    }

    @Test
    fun `dub with its own intro - everything comes later by the difference`() {
        val r = SkipAlign.align(listOf(op, ed), 1432.0)
        assertEquals(SkipAlign.How.GUESS, r.opening!!.how)
        assertEquals(102.0, r.stamps[0].start, 0.001)
        assertEquals(1312.0, r.stamps[1].start, 0.001)
    }

    @Test
    fun `shorter video - marks come earlier`() {
        val r = SkipAlign.align(listOf(op, ed), 1410.0)
        assertEquals(80.0, r.stamps[0].start, 0.001)
    }

    @Test
    fun `another cut of the episode - marks are not used`() {
        val r = SkipAlign.align(listOf(op, ed), 1820.0)
        assertTrue(r.stamps.isEmpty())
        assertNotNull(SkipAlign.nearest(listOf(op, ed), 1820.0, ending = false))
    }

    @Test
    fun `the mark made on the closest length wins`() {
        val other = SkipMark(ChapterType.Opening, 100.0, 190.0, 1430.0)
        val r = SkipAlign.align(listOf(op, other), 1430.5)
        assertEquals(100.0, r.stamps[0].start, 0.001)
    }

    @Test
    fun `hand correction - banner before the opening, own credits after the ending`() {
        // 1440 s: 5 s of a banner before the opening and 15 s of the dub's credits at the very end.
        val guess = SkipAlign.align(listOf(op, ed), 1440.0)
        val lead = SkipAlign.leadFor(guess.opening!!, 95.0)
        val tail = SkipAlign.tailFor(guess.ending!!, 1305.0)
        assertEquals(5.0, lead, 0.001)
        assertEquals(15.0, tail, 0.001)
        val fixed = SkipAlign.align(listOf(op, ed), 1440.0, SkipShift(lead, tail))
        assertEquals(95.0, fixed.stamps[0].start, 0.001)
        assertEquals(1305.0, fixed.stamps[1].start, 0.001)
        assertEquals(SkipAlign.How.MANUAL, fixed.ending!!.how)
    }

    @Test
    fun `end is clipped to the video`() {
        val r = SkipAlign.align(listOf(SkipMark(ChapterType.Ending, 1300.0, 1420.0, 1420.0)), 1380.0)
        assertEquals(1380.0, r.stamps.single().end, 0.001)
    }

    @Test
    fun `signed seconds`() {
        assertEquals("+7 с", signedSeconds(7.2))
        assertEquals("−3 с", signedSeconds(-3.4))
        assertEquals("0 с", signedSeconds(0.1))
    }
}
