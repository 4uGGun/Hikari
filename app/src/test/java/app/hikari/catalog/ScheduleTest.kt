package app.hikari.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Calendar

class ScheduleTest {
    /** Tuesday, 10 November 2026, 12:00 on the device. */
    private val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 10, 12, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun at(days: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, days)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
    }.timeInMillis

    private fun iso(ms: Long) = OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).toString()

    private fun anime(next: Long?, aired: Int = 7, episodes: Int = 12) = CatalogAnime(
        id = 1, name = "Anime", status = "ongoing", episodes = episodes, episodesAired = aired, nextEpisodeAt = next?.let(::iso),
    )

    @Test
    fun parsesShikimoriDates() {
        assertEquals(1_762_527_600_000L, Schedule.parseTime("2025-11-07T18:00:00.000+03:00"))
        assertNull(Schedule.parseTime(null))
        assertNull(Schedule.parseTime("скоро"))
    }

    @Test
    fun daysInWords() {
        assertEquals("Сегодня", Schedule.dayTitle(at(0, 1), now))
        assertEquals("Завтра", Schedule.dayTitle(at(1, 23), now))
        assertEquals("Вчера", Schedule.dayTitle(at(-1, 0), now))
        assertEquals("Пятница, 13 ноября", Schedule.dayTitle(at(3, 9), now))
        assertEquals("сегодня в 18:00", Schedule.whenText(at(0, 18), now))
        assertEquals("завтра в 09:30", Schedule.whenText(at(1, 9, 30), now))
        assertEquals("в четверг в 18:00", Schedule.whenText(at(2, 18), now))
        assertEquals("в воскресенье", Schedule.dayText(at(-2, 18), now))
        // A week ahead is a date, not «во вторник».
        assertEquals("17 ноября в 18:00", Schedule.whenText(at(7, 18), now))
        assertEquals("во вторник в 18:00", Schedule.whenText(at(7, 18), at(4, 12)))
        assertEquals("по вторникам", Schedule.weekdayEvery(now))
        assertEquals(3, Schedule.daysBetween(now, at(3, 0)))
        assertEquals(-1, Schedule.daysBetween(now, at(-1, 23)))
    }

    @Test
    fun shikimoriNextEpisode() {
        assertEquals("Серия 8 выйдет в четверг в 18:00", Schedule.nextEpisodeText(anime(at(2, 18)), now))
        assertEquals("Серия 8 вышла сегодня в 10:00", Schedule.nextEpisodeText(anime(at(0, 10)), now))
        assertNull(Schedule.nextEpisodeText(anime(at(-1, 12)), now))
        assertEquals(12, Schedule.nextEpisode(anime(null, aired = 12, episodes = 12)))
        assertEquals(1, Schedule.nextEpisode(anime(null, aired = 0, episodes = 0)))
    }
}
