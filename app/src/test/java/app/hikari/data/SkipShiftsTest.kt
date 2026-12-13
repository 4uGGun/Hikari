package app.hikari.data

import app.hikari.catalog.SkipShift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipShiftsTest {
    @Test
    fun `quality is not a part of the dub`() {
        assertEquals("anilibria", SkipShifts.dubKey("AniLibria 1080p"))
        assertEquals(SkipShifts.dubKey("AniLibria 1080p"), SkipShifts.dubKey("AniLibria · 720p"))
        assertEquals(SkipShifts.key(7, "AniDUB (720p)"), SkipShifts.key(7, "anidub"))
    }

    @Test
    fun `shift survives saving`() {
        val s = SkipShift(lead = 5.5, tail = null)
        assertEquals(s, SkipShifts.decode(SkipShifts.encode(s)))
        assertEquals(SkipShift(tail = 12.0), SkipShifts.decode(SkipShifts.encode(SkipShift(tail = 12.0))))
        assertTrue(SkipShifts.decode(null).isEmpty)
    }
}
