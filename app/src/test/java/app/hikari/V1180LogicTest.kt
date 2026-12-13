package app.hikari

import app.hikari.catalog.CachedScores
import app.hikari.catalog.ExternalCatalogs
import app.hikari.catalog.TitleScores
import app.hikari.catalog.averageScore
import app.hikari.catalog.formatScore
import app.hikari.data.LibrarySort
import app.hikari.data.MonthCount
import app.hikari.data.RatingSource
import app.hikari.data.computeWatchStats
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.LibraryItem
import app.hikari.data.watchTimeText
import app.hikari.ui.DeepLink
import app.hikari.ui.favorites.librarySorted
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class V1180LogicTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 24L * 60 * 60 * 1000
    private val min = 60_000L
    private val now = Calendar.getInstance(utc).apply {
        clear()
        set(2026, Calendar.MARCH, 15, 12, 0)
    }.timeInMillis

    private fun anime(id: Long, title: String, genre: String? = null, linked: Long? = null, catalog: Long? = null) =
        AnimeEntity(id = id, source = 2L, url = "/a/$id", title = title, genre = genre, linkedAnimeId = linked, catalogId = catalog)

    private fun ep(id: Long, animeId: Long, n: Float, seen: Boolean, at: Long, pos: Long = 0, dur: Long = 24 * min) =
        EpisodeEntity(
            id = id, animeId = animeId, url = "/e/$id", name = "", episodeNumber = n, seen = seen,
            lastPositionMs = pos, durationMs = dur, lastWatchedAt = at,
        )

    @Test
    fun statsCountOneTitleInTwoSourcesOnce() {
        val anime = listOf(
            anime(1, "Тайтл А", genre = "Экшен, Комедия", linked = 2), // the catalogue entry
            anime(2, "Title A", genre = "Action", catalog = 1),
            anime(4, "Title A (another source)", catalog = 1),
            anime(3, "Тайтл Б", genre = "комедия"),
        )
        val episodes = listOf(
            ep(10, 2, 1f, seen = true, at = now - 2 * day),
            ep(11, 4, 1f, seen = true, at = now - day), // the same episode in another source
            ep(12, 2, 2f, seen = false, at = now - day, pos = 10 * min),
            ep(13, 3, 1f, seen = true, at = now),
            ep(14, 3, 2f, seen = false, at = 0), // never opened
        )
        val s = computeWatchStats(episodes, anime, now, utc)
        assertEquals(2, s.episodes)
        assertEquals(2, s.titles)
        assertEquals(82 * min, s.watchMs)
        assertEquals(3, s.streak)
        assertEquals(3, s.bestStreak)
        assertEquals(3, s.activeDays30)
        assertEquals(6, s.months.size)
        assertEquals(MonthCount(2025, 9, 0), s.months.first())
        assertEquals(MonthCount(2026, 2, 2), s.months.last())
        assertTrue(s.months.dropLast(1).all { it.episodes == 0 })
        assertEquals("комедия", s.genres.first().first.lowercase())
        assertEquals(2, s.genres.first().second)
        assertEquals(setOf("Тайтл А", "Тайтл Б"), s.topTitles.map { it.first }.toSet())
    }

    @Test
    fun streakStartsYesterdayWhenTodayIsEmpty() {
        val a = listOf(anime(1, "A"))
        val eps = listOf(5L, 4L, 3L, 1L).mapIndexed { i, back -> ep(20L + i, 1, i + 1f, seen = true, at = now - back * day) }
        val s = computeWatchStats(eps, a, now, utc)
        assertEquals(1, s.streak)
        assertEquals(3, s.bestStreak)
        assertEquals(4, s.activeDays30)
        assertEquals(0, computeWatchStats(listOf(ep(30, 1, 1f, seen = true, at = now - 3 * day)), a, now, utc).streak)
        assertTrue(computeWatchStats(emptyList(), emptyList(), now, utc).isEmpty)
    }

    @Test
    fun watchTimeIsShort() {
        assertEquals("45 мин", watchTimeText(45 * min))
        assertEquals("1 ч 22 мин", watchTimeText(82 * min))
        assertEquals("1 д 2 ч", watchTimeText(26 * 60 * min))
    }

    @Test
    fun scoresPickAndAverage() {
        val s = TitleScores(shikimori = 8.5, mal = 8.7, anilist = null)
        assertEquals(8.7, s.pick(RatingSource.MAL)!!, 1e-9)
        assertNull(s.pick(RatingSource.ANILIST))
        assertEquals(8.6, s.pick(RatingSource.AVERAGE)!!, 1e-9)
        assertNull(averageScore(listOf(null, 0.0)))
        assertEquals("Shikimori 8.5 · MAL 8.7", s.summary())
        assertNull(TitleScores().summary())
        assertEquals("8.0", formatScore(8.0))
        assertNull(formatScore(0.0))
    }

    @Test
    fun cachedScoresSurviveTheFile() {
        val text = ExternalCatalogs.encodeScores(
            mapOf(5L to CachedScores(shikimori = 8.1, shikimoriAt = 100, mal = 8.2, malAt = 200, anilistAt = 300)),
        )
        val back = ExternalCatalogs.decodeScores(text)[5L]!!
        assertEquals(TitleScores(8.1, 8.2, null), back.scores())
        assertEquals(200L, back.malAt)
        assertEquals(300L, back.anilistAt)
        assertTrue(ExternalCatalogs.decodeScores("").isEmpty())
    }

    @Test
    fun jikanAndAniListAreRead() {
        val jikan = Json.parseToJsonElement(
            """{"title":"Sousou no Frieren","title_english":"Frieren: Beyond Journey's End","synopsis":"An elf mage.\n\n[Written by MAL Rewrite]","genres":[{"name":"Adventure"},{"name":"Drama"}],"themes":[{"name":"Drama"}],"studios":[{"name":"Madhouse"}],"episodes":28,"score":9.3,"url":"https://myanimelist.net/anime/52991"}""",
        ).jsonObject
        val mal = ExternalCatalogs.parseJikan(jikan)
        assertEquals("Frieren: Beyond Journey's End", mal.title)
        assertEquals("An elf mage.", mal.description)
        assertEquals(listOf("Adventure", "Drama"), mal.genres)
        assertEquals(listOf("Madhouse"), mal.studios)
        assertEquals(28, mal.episodes)
        assertEquals(9.3, mal.score!!, 1e-9)

        val anilist = Json.parseToJsonElement(
            """{"title":{"romaji":"Sousou no Frieren","english":null},"description":"An elf <i>mage</i>.<br><br>(Source: Crunchyroll)","genres":["Adventure","Drama",""],"studios":{"nodes":[{"name":"Madhouse"}]},"episodes":28,"averageScore":91,"siteUrl":"https://anilist.co/anime/154587"}""",
        ).jsonObject
        val a = ExternalCatalogs.parseAniList(anilist)
        assertEquals("Sousou no Frieren", a.title)
        assertEquals("An elf mage.", a.description)
        assertEquals(listOf("Adventure", "Drama"), a.genres)
        assertEquals(listOf("Madhouse"), a.studios)
        assertEquals(9.1, a.score!!, 1e-9)
    }

    @Test
    fun librarySortsByScore() {
        val items = listOf(
            LibraryItem(anime(1, "Б"), 0, 0, 0),
            LibraryItem(anime(2, "А"), 0, 0, 0),
            LibraryItem(anime(3, "В"), 0, 0, 0),
        )
        // Without a score the title goes last.
        assertEquals(listOf(3L, 1L, 2L), items.librarySorted(LibrarySort.SCORE, mapOf(1L to 7.5, 3L to 8.9)).map { it.anime.id })
    }

    @Test
    fun shortcutLinksAreParsed() {
        fun parse(link: String) = DeepLink.parse(link) { null }
        assertEquals(DeepLink.Open(DeepLink.SCREEN_STATS), parse(DeepLink.openLink(DeepLink.SCREEN_STATS)))
        assertEquals(DeepLink.Open(DeepLink.SCREEN_SEARCH), parse("hikari://open/Search"))
        assertNull(parse("hikari://open/settings"))
        assertEquals(DeepLink.Anime(42), parse(DeepLink.animeLink(42)))
        assertNull(parse("hikari://anime/abc"))
        assertEquals(DeepLink.Continue(null), parse(DeepLink.continueLink(null)))
        assertEquals(DeepLink.Continue(7), parse("hikari://continue/7?from=widget"))
    }
}
