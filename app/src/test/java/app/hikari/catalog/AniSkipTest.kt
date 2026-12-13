package app.hikari.catalog

import eu.kanade.tachiyomi.animesource.model.ChapterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniSkipTest {
    private val body = """
        {"found":true,"results":[
          {"interval":{"startTime":1300.0,"endTime":1390.0},"skipType":"ed","skipId":"b","episodeLength":1420.0},
          {"interval":{"startTime":90.5,"endTime":180.4},"skipType":"op","skipId":"a","episodeLength":1420.0},
          {"interval":{"startTime":10.0,"endTime":12.0},"skipType":"recap","skipId":"c","episodeLength":1420.0}
        ]}
    """.trimIndent()

    @Test
    fun `openings and endings sorted, short parts dropped`() {
        val list = AniSkip.parse(body)
        assertEquals(listOf(ChapterType.Opening, ChapterType.Ending), list.map { it.type })
        assertEquals(90.5, list[0].start, 0.001)
        assertEquals(180.4, list[0].end, 0.001)
    }

    @Test
    fun `end is clipped to the episode length`() {
        val list = AniSkip.parse(body, lengthSec = 1380)
        assertEquals(1380.0, list.last().end, 0.001)
    }

    @Test
    fun `nothing found`() {
        assertTrue(AniSkip.parse("""{"found":false,"results":[]}""").isEmpty())
    }

    @Test
    fun `marks keep the length of the video they were made on`() {
        val marks = AniSkip.parseMarks(body)
        assertTrue(marks.isNotEmpty())
        assertTrue(marks.all { it.episodeLength == 1420.0 })
    }

    @Test
    fun `the same mark from both answers is kept once`() {
        val marks = AniSkip.parseMarks(body)
        assertEquals(marks.size, AniSkip.merge(marks + marks).size)
    }
}
