package app.hikari.data

import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.ReleaseRow
import eu.kanade.tachiyomi.animesource.model.SAnime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ReleaseForecastTest {
    /** Tuesday, 10 November 2026, 12:00 on the device. */
    private val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 10, 12, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun at(days: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, days)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
    }.timeInMillis

    private fun ep(n: Int, upload: Long = 0, fetch: Long = 0, animeId: Long = 7) =
        EpisodeEntity(id = animeId * 1000 + n, animeId = animeId, url = "/e/$n", name = "Серия $n", episodeNumber = n.toFloat(), dateUpload = upload, dateFetch = fetch)

    /** Episodes 1–[count], the last one [lastDaysAgo] days ago at 20:15, one every [every] days. */
    private fun weekly(count: Int, lastDaysAgo: Int, every: Int = 7) =
        (1..count).map { n -> ep(n, upload = at(-lastDaysAgo - (count - n) * every, 20, 15)) }

    @Test
    fun weeklyRhythmOfTheSource() {
        // The source puts out a dubbed episode every Saturday at 20:15; the last one 3 days ago.
        val p = ReleaseForecast.pattern(weekly(6, lastDaysAgo = 3), now)!!
        assertEquals(7, p.intervalDays)
        assertTrue(p.timeKnown)
        assertEquals(7, p.nextNumber)
        val f = ReleaseForecast.forecast(weekly(6, lastDaysAgo = 3), SAnime.ONGOING, now)!!
        assertFalse(f.overdue)
        assertEquals(at(4, 20, 15), f.at)
        assertEquals("Серия 7 ожидается в субботу в 20:15", ReleaseForecast.text(f, now))
        assertEquals("по субботам", ReleaseForecast.rhythmText(f.pattern))
    }

    @Test
    fun batchesAndCheckTimes() {
        // The first six came at once when the title was added, then one a week found by the background check.
        val first = (1..6).map { ep(it, fetch = at(-21, 9) + it * 60_000L) }
        val then = listOf(ep(7, fetch = at(-14, 15)), ep(8, fetch = at(-7, 13)), ep(9, fetch = at(0, 9)))
        val p = ReleaseForecast.pattern(first + then, now)!!
        assertEquals(7, p.intervalDays)
        // Check times are not release times: the day only.
        assertFalse(p.timeKnown)
        val f = ReleaseForecast.forecast(first + then, SAnime.UNKNOWN, now)!!
        assertEquals("Серия 10 ожидается 17 ноября", ReleaseForecast.text(f, now))
    }

    @Test
    fun noForecastWithoutRhythm() {
        // Too few dates; one odd gap; the source says it is finished; given up long ago.
        assertNull(ReleaseForecast.pattern(listOf(ep(1, upload = at(-3, 10))), now))
        assertNull(ReleaseForecast.pattern(listOf(ep(1, upload = at(-10, 10)), ep(2, upload = at(-7, 10))), now))
        assertNull(ReleaseForecast.forecast(weekly(6, lastDaysAgo = 3), SAnime.COMPLETED, now))
        assertNull(ReleaseForecast.forecast(weekly(6, lastDaysAgo = 30), SAnime.ONGOING, now))
        // Dates only (midnight UTC): no time of day.
        val dates = (1..4).map { n -> ep(n, upload = (at(-3 - (4 - n) * 7, 12) / 86_400_000L) * 86_400_000L) }
        assertFalse(ReleaseForecast.pattern(dates, now)!!.timeKnown)
    }

    @Test
    fun lateEpisode() {
        // Every Sunday, the last one 9 days ago: due two days ago.
        val f = ReleaseForecast.forecast(weekly(5, lastDaysAgo = 9), SAnime.ONGOING, now)!!
        assertTrue(f.overdue)
        assertEquals("Серия 6 задерживается", ReleaseForecast.text(f, now))
    }

    private fun row(e: EpisodeEntity, owner: Long, title: String, status: Int = SAnime.ONGOING) =
        ReleaseRow(e, entrySource = 1, entryStatus = status, ownerId = owner, ownerTitle = title, ownerCover = null, ownerSource = 1)

    @Test
    fun calendarOfTheFavourites() {
        val rows = weekly(6, lastDaysAgo = 3).map { row(it, 1, "Фрирен") } +
            // Every 3 days, the last one today at 10:00.
            (1..5).map { n -> row(ep(n, upload = at(-(5 - n) * 3, 10), animeId = 8), 2, "Дандадан") } +
            weekly(5, lastDaysAgo = 9).map { row(it.copy(animeId = 9, id = 9000L + it.id), 3, "Магическая битва") } +
            // Came out yesterday, but no rhythm yet.
            listOf(row(ep(1, upload = at(-1, 18), animeId = 10), 4, "Новинка"))
        val cal = ReleaseForecast.calendar(rows, now)
        assertEquals(15, cal.days.size)
        val today = cal.days[7]
        // The late one first, then today's release.
        assertEquals(listOf("Магическая битва", "Дандадан"), today.items.map { it.title.title })
        assertTrue(today.items[0].forecast!!.overdue)
        assertEquals(listOf(5f), today.items[1].released.map { it.episodeNumber })
        // Three days ago Frieren came out; in four days the next one is expected.
        assertTrue(cal.days[4].items.any { it.title.title == "Фрирен" && it.forecast == null })
        val saturday = cal.days[11].items.first { it.title.title == "Фрирен" }
        assertEquals(7, saturday.forecast!!.episode)
        // Dandadan: every 3 days, numbered on.
        assertEquals(6, cal.days[10].items.single { it.title.title == "Дандадан" }.forecast!!.episode)
        assertEquals(7, cal.days[13].items.single { it.title.title == "Дандадан" }.forecast!!.episode)
        assertNotNull(cal.days[6].items.singleOrNull { it.title.title == "Новинка" })
        assertEquals(1, cal.unknown)
    }
}
