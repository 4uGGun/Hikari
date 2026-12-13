package app.hikari

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogKind
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogStudio
import app.hikari.catalog.Shikimori
import app.hikari.catalog.seasonOptions
import app.hikari.catalog.seasonTitle
import app.hikari.data.AppTab
import app.hikari.data.HistoryTitle
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.UpdateRow
import app.hikari.data.isFinished
import app.hikari.player.VideoPreference
import app.hikari.ui.updates.checkedText
import app.hikari.updates.UpdateResult
import app.hikari.updates.episodesText
import app.hikari.updates.groupUpdates
import app.hikari.updates.notificationLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class V1100LogicTest {
    private fun ep(id: Long, n: Float, animeId: Long = 1, seen: Boolean = false, at: Long = 0, name: String = "") =
        EpisodeEntity(id = id, animeId = animeId, url = "/e/$id", name = name, episodeNumber = n, seen = seen, dateFetch = at)

    private fun row(e: EpisodeEntity, owner: Long, ownerSource: Long = Shikimori.SOURCE_ID, entrySource: Long = 7, title: String = "T$owner") =
        UpdateRow(e, entrySource = entrySource, ownerId = owner, ownerTitle = title, ownerCover = null, ownerSource = ownerSource)

    private fun calendar(year: Int, month: Int, day: Int, hour: Int = 12): Calendar =
        Calendar.getInstance().apply { clear(); set(year, month - 1, day, hour, 0) }

    // --- History ---

    @Test
    fun historyPlayButtonOnlyForUnfinishedEpisodes() {
        val base = EpisodeEntity(id = 1, animeId = 1, url = "/e/1", name = "", episodeNumber = 1f, durationMs = 1_000_000)
        assertFalse(base.isFinished(0.9f))
        assertFalse(base.copy(lastPositionMs = 500_000).isFinished(0.9f))
        assertTrue(base.copy(lastPositionMs = 950_000).isFinished(0.9f))
        assertTrue(base.copy(seen = true).isFinished(0.9f))
        // Without a known length only the «просмотрено» mark counts.
        assertFalse(base.copy(durationMs = 0, lastPositionMs = 950_000).isFinished(0.9f))
        val title = HistoryTitle(1, "T", null, 1, base.copy(lastPositionMs = 300_000), 1, 0, 0, 12, listOf(1), listOf(1))
        assertTrue(title.isUnfinished(0.9f))
        assertFalse(title.copy(last = base.copy(seen = true)).isUnfinished(0.9f))
        assertFalse(title.favorite)
    }

    // --- The dub the title was watched with ---

    @Test
    fun dubKeyDropsQuality() {
        assertEquals("anilibria", VideoPreference.dubKey("AniLibria 1080p"))
        assertEquals("anilibria", VideoPreference.dubKey("AniLibria · HD"))
        assertEquals("studio band", VideoPreference.dubKey("Studio Band (720p, mp4)"))
        assertEquals("", VideoPreference.dubKey("1080p"))
        assertEquals("", VideoPreference.dubKey("Авто"))
    }

    @Test
    fun preferredVideoIsScored() {
        val pref = VideoPreference("Kodik", "AniLibria 1080p")
        assertEquals(4, pref.score("Kodik", "AniLibria 1080p"))
        assertEquals(3, pref.score("kodik", "AniLibria 720p"))
        assertEquals(2, pref.score("Aniboom", "AniLibria · HD"))
        assertEquals(1, pref.score("Kodik", "AniDUB 1080p"))
        assertEquals(0, pref.score("Aniboom", "AniDUB 1080p"))
        // Videos of a server that differ only in quality.
        assertEquals(2, VideoPreference("Kodik", "1080p").score("Kodik", "720p"))
        // The dub is a server on one source and a part of the title on another.
        assertEquals(2, VideoPreference("AniLibria", null).score("Kodik", "AniLibria 720p"))
        assertEquals(0, VideoPreference(null, null).score("Kodik", "AniLibria"))
        assertFalse(VideoPreference(" ", null).isSet)
        assertEquals("AniLibria 1080p", pref.label)
        assertEquals("Kodik", VideoPreference("Kodik", "720p").label)
    }

    // --- «Уведомления» ---

    @Test
    fun episodesAreDescribedShortly() {
        assertEquals("Серия 12", episodesText(listOf(ep(1, 12f))))
        assertEquals("Серии 12–13", episodesText(listOf(ep(2, 13f), ep(1, 12f))))
        assertEquals("Серии 1–3, 5", episodesText(listOf(ep(1, 1f), ep(2, 2f), ep(3, 3f), ep(5, 5f))))
        assertEquals("Серии 6, 6.5", episodesText(listOf(ep(1, 6f), ep(2, 6.5f))))
        assertEquals("7 новых серий", episodesText((1..7).map { ep(it.toLong(), it * 2f) }))
        assertEquals("Спешл", episodesText(listOf(ep(1, -1f, name = "Спешл"))))
        assertEquals("2 новые серии", episodesText(listOf(ep(1, -1f), ep(2, 3f))))
        assertEquals("", episodesText(emptyList()))
    }

    @Test
    fun updatesAreGroupedByDayAndTitle() {
        val day = { at: Long -> if (at >= 100) "Сегодня" else "Вчера" }
        val rows = listOf(
            row(ep(13, 13f, animeId = 10, at = 150), owner = 1),
            row(ep(12, 12f, animeId = 10, at = 150), owner = 1),
            row(ep(5, 5f, animeId = 20, at = 120, seen = true), owner = 2),
            row(ep(4, 4f, animeId = 20, at = 50), owner = 2),
            // The source entry is a favourite too: the episode shows up once, under the Shikimori page.
            row(ep(13, 13f, animeId = 10, at = 150), owner = 10, ownerSource = 7),
            row(ep(14, 14f, animeId = 10, at = 150), owner = 10, ownerSource = 7, title = "Source title"),
        )
        val days = groupUpdates(rows, day)
        assertEquals(listOf("Сегодня", "Вчера"), days.map { it.title })
        val today = days[0].groups
        assertEquals(listOf(1L, 2L), today.map { it.ownerId })
        assertEquals(listOf(12f, 13f, 14f), today[0].episodes.map { it.episodeNumber })
        assertEquals("Серии 12–14", today[0].episodesText)
        assertEquals("T1 — серии 12–14", notificationLine(today[0]))
        assertTrue(today[1].unseen.isEmpty())
        assertEquals(listOf(4L), days[1].groups.single().episodes.map { it.id })
        assertEquals(7L, today[0].entrySource)
    }

    @Test
    fun updateResultMessage() {
        val r = row(ep(1, 1f, at = 1), owner = 1)
        assertEquals("В библиотеке пока пусто", UpdateResult(0, 0, 0, 0, emptyList()).message)
        assertEquals("Источник не выбран ни для одного тайтла", UpdateResult(2, 0, 0, 2, emptyList()).message)
        assertEquals("Новых серий нет", UpdateResult(3, 3, 0, 0, emptyList()).message)
        val found = UpdateResult(3, 2, 1, 1, listOf(r, r.copy(ownerId = 5)))
        assertEquals(1, found.newCount)
        assertEquals("Новых серий: 1 · не удалось обновить: 1 · без источника: 1", found.message)
    }

    @Test
    fun lastCheckIsShown() {
        val now = calendar(2026, 5, 10, 18).timeInMillis
        val today = calendar(2026, 5, 10, 9).timeInMillis
        assertEquals("Проверка… 40%", checkedText(today, 0.4f, now))
        assertEquals("Новые серии из библиотеки", checkedText(0, null, now))
        assertEquals("Проверено сегодня в 09:00", checkedText(today, null, now))
        assertEquals("Проверено вчера в 12:00", checkedText(calendar(2026, 5, 9).timeInMillis, null, now))
        assertEquals("Проверено 2 мая в 12:00", checkedText(calendar(2026, 5, 2).timeInMillis, null, now))
    }

    @Test
    fun updatesTabIsThereByDefault() {
        assertEquals(listOf(AppTab.HOME, AppTab.SEARCH, AppTab.FAVORITES, AppTab.ACTIVITY, AppTab.SETTINGS), AppTab.DEFAULT)
        assertEquals(AppTab.DEFAULT, AppTab.decode(AppTab.encode(AppTab.DEFAULT)))
    }

    // --- Catalog filters ---

    @Test
    fun allShikimoriFiltersGoToTheRequest() {
        val now = calendar(2026, 5, 10)
        val f = CatalogFilter(
            listing = CatalogListing.POPULAR,
            statuses = setOf("released", "ongoing"),
            kinds = setOf("movie", "tv"),
            genres = setOf(10, 1),
            excludedGenres = setOf(12),
            demographic = 27,
            yearFrom = 2010,
            yearTo = 2015,
            minScore = 7,
            durationFrom = 20,
            ratings = setOf("r", "pg_13"),
            origins = setOf("original", "manga"),
            studio = CatalogStudio(11, "Madhouse"),
        )
        val args = Shikimori.listArgs(f, page = 1, limit = 30, censored = true, now = now)
        assertTrue("status: \"ongoing,released\"" in args)
        assertTrue("kind: \"tv,movie\"" in args)
        assertTrue("genre: \"1,10,27,!12\"" in args)
        assertTrue("season: \"2010_2015\"" in args)
        assertTrue("score: 7" in args)
        assertTrue("duration: \"D,F\"" in args)
        assertTrue("rating: \"pg_13,r\"" in args)
        assertTrue("origin: \"manga,original\"" in args)
        assertTrue("studio: \"11\"" in args)
        // Picking «TV-сериал» covers its lengths.
        assertEquals(setOf("tv"), CatalogFilter(kinds = setOf("tv", "tv_13")).allKinds)
        assertEquals(setOf("tv_13", "movie"), CatalogFilter(kinds = setOf("tv_13", "movie")).allKinds)
    }

    @Test
    fun yearSliderBecomesASeason() {
        val now = calendar(2026, 5, 10)
        assertNull(CatalogFilter().seasonValue(now))
        assertEquals("fall_2025", CatalogFilter(season = "fall_2025").seasonValue(now))
        assertEquals("2012_2018", CatalogFilter(yearFrom = 2012, yearTo = 2018, season = "fall_2025").seasonValue(now))
        assertEquals("2020_2027", CatalogFilter(yearFrom = 2020).seasonValue(now))
        assertEquals("1917_1990", CatalogFilter(yearTo = 1990).seasonValue(now))
        assertEquals("2024", CatalogFilter(yearFrom = 2024, yearTo = 2024).seasonValue(now))
        assertEquals(
            "winter_2024,fall_2024",
            CatalogFilter(yearFrom = 2024, yearTo = 2024, quarters = setOf("fall", "winter")).seasonValue(now),
        )
        assertEquals("до 1990", seasonTitle("1917_1990"))
        assertEquals("Зима 2024, Осень 2024", seasonTitle("winter_2024,fall_2024"))
        assertEquals("2010–2015", seasonTitle("2010_2015"))
        assertEquals("2025 год", seasonTitle("2025"))
        assertEquals("2010-е", seasonTitle("201x"))
    }

    @Test
    fun quickSeasonsFollowTheDate() {
        val values = seasonOptions(calendar(2026, 5, 10)).map { it.value }
        assertEquals(listOf("summer_2026", "spring_2026", "winter_2026", "fall_2025", "2026", "2025", "2023_2024"), values)
        val december = seasonOptions(calendar(2026, 12, 1)).map { it.value }
        assertEquals("winter_2027", december.first())
    }

    @Test
    fun durationBecomesShikimoriGroups() {
        assertNull(CatalogFilter().durationGroups)
        assertEquals("S", CatalogFilter(durationTo = 9).durationGroups)
        assertEquals("D", CatalogFilter(durationFrom = 15, durationTo = 28).durationGroups)
        assertEquals("D,F", CatalogFilter(durationFrom = 20).durationGroups)
        assertEquals("S,D", CatalogFilter(durationTo = 25).durationGroups)
        // All three groups: no filter at all.
        assertNull(CatalogFilter(durationFrom = 5, durationTo = 60).durationGroups)
    }

    @Test
    fun lengthAndEpisodesAreCheckedOnTheLoadedPages() {
        fun anime(episodes: Int, aired: Int = 0, duration: Int? = 24) =
            CatalogAnime(id = 1, name = "A", episodes = episodes, episodesAired = aired, duration = duration)
        val f = CatalogFilter(episodesFrom = 10, episodesTo = 26, durationFrom = 20)
        assertTrue(f.hasLocalChecks)
        assertTrue(f.matchesLocally(anime(12)))
        assertFalse(f.matchesLocally(anime(50)))
        assertFalse(f.matchesLocally(anime(6)))
        assertTrue(f.matchesLocally(anime(0, aired = 11)))
        assertFalse(f.matchesLocally(anime(0)))
        assertFalse(f.matchesLocally(anime(12, duration = 5)))
        assertTrue(f.matchesLocally(anime(12, duration = null)))
        assertFalse(CatalogFilter(minScore = 8).hasLocalChecks)
    }

    @Test
    fun sheetAndListingChipsAgree() {
        val old = CatalogFilter(listing = CatalogListing.ONGOING, kind = CatalogKind.MOVIE)
        assertEquals(CatalogFilter(listing = CatalogListing.ONGOING, kinds = setOf("movie")), old.applied())
        val withStatus = CatalogFilter(listing = CatalogListing.ONGOING, statuses = setOf("released")).applied()
        assertEquals(CatalogListing.POPULAR, withStatus.listing)
        assertEquals(setOf("released"), CatalogFilter(listing = CatalogListing.TOP, statuses = setOf("released")).applied().statuses)
        assertEquals(CatalogListing.TOP, CatalogFilter(listing = CatalogListing.TOP, statuses = setOf("released")).applied().listing)
        assertTrue(withStatus.withListing(CatalogListing.ANNOUNCED).statuses.isEmpty())
        assertEquals(setOf("released"), withStatus.withListing(CatalogListing.TOP).statuses)
        val many = CatalogFilter(
            statuses = setOf("released"), yearFrom = 2010, minScore = 7, genres = setOf(1, 2), excludedGenres = setOf(3),
            studio = CatalogStudio(11, "Madhouse"), episodesTo = 12,
        )
        assertEquals(8, many.activeCount)
    }
}
