package app.hikari

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogLinker
import app.hikari.data.AppSettings
import app.hikari.data.AppTab
import app.hikari.data.HistoryTitle
import app.hikari.data.db.EntryStats
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.HistoryRow
import app.hikari.data.groupHistory
import app.hikari.ui.components.reorderStep
import app.hikari.ui.details.FoundSource
import app.hikari.ui.details.PinnedPick
import app.hikari.ui.details.SourceOption
import app.hikari.ui.details.pinnedPick
import app.hikari.ui.history.episodeLine
import app.hikari.ui.settings.withTab
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class V190LogicTest {
    // --- The pinned source is chosen by itself ---

    private fun found(id: Long, loading: Boolean = false, hit: Boolean = true) =
        FoundSource(id, "s$id", "ru", loading = loading, matches = if (hit) listOf(SAnime.create()) else emptyList())

    private fun option(id: Long, loading: Boolean = false, error: String? = null, episodes: Int = 1) = SourceOption(
        entryId = id * 100, sourceId = id, name = "s$id", lang = "ru", loading = loading, error = error,
        episodes = List(episodes) { EpisodeEntity(animeId = id * 100, url = "/e$it", name = "Серия ${it + 1}") },
    )

    @Test
    fun firstPinnedSourceWithTheTitleIsUsed() {
        val pinned = listOf(1L, 2L, 3L)
        // The first pinned source has the title.
        assertEquals(PinnedPick.Use(100), pinnedPick(pinned, listOf(found(1), found(2)), listOf(option(1), option(2))))
        // It does not: the next one.
        assertEquals(PinnedPick.Use(200), pinnedPick(pinned, listOf(found(1, hit = false), found(2)), listOf(option(2))))
        // It was not searched at all (switched off): the next one.
        assertEquals(PinnedPick.Use(300), pinnedPick(pinned, listOf(found(3)), listOf(option(3))))
        // Its entry could not be prepared: the next one.
        assertEquals(PinnedPick.Use(300), pinnedPick(pinned, listOf(found(2), found(3)), listOf(option(3)), failed = setOf(2L)))
    }

    @Test
    fun waitsForPinnedSourcesAheadInTheOrder() {
        val pinned = listOf(1L, 2L)
        // The first one is still searching, though the second one has found the title.
        assertEquals(PinnedPick.Wait, pinnedPick(pinned, listOf(found(1, loading = true), found(2)), listOf(option(2))))
        // Found, but its entry is not ready yet.
        assertEquals(PinnedPick.Wait, pinnedPick(pinned, listOf(found(1)), emptyList()))
        // No pinned source has it; other sources do not matter here.
        assertEquals(PinnedPick.None, pinnedPick(pinned, listOf(found(1, hit = false), found(2, hit = false), found(9)), listOf(option(9))))
        assertEquals(PinnedPick.None, pinnedPick(emptyList(), listOf(found(9)), listOf(option(9))))
        // Found, but its episodes are still loading.
        assertEquals(PinnedPick.Wait, pinnedPick(pinned, listOf(found(1), found(2)), listOf(option(1, loading = true), option(2))))
    }

    @Test
    fun pinnedSourceWithoutEpisodesIsPassedOver() {
        val pinned = listOf(1L, 2L)
        // The first pinned source has the title but no episodes there: the next one.
        assertEquals(PinnedPick.Use(200), pinnedPick(pinned, listOf(found(1), found(2)), listOf(option(1, episodes = 0), option(2))))
        // Its episodes failed to load: the next one.
        assertEquals(PinnedPick.Use(200), pinnedPick(pinned, listOf(found(1), found(2)), listOf(option(1, error = "timeout"), option(2))))
        // No pinned source has episodes: nothing is chosen, the page stays on «Все».
        assertEquals(PinnedPick.None, pinnedPick(pinned, listOf(found(1), found(2), found(9)), listOf(option(1, episodes = 0), option(2, episodes = 0), option(9))))
        // The check can come from elsewhere (the database).
        assertEquals(PinnedPick.Use(200), pinnedPick(pinned, listOf(found(1), found(2)), listOf(option(1), option(2)), hasEpisodes = { it.sourceId == 2L }))
    }

    // --- History by titles ---

    private fun row(episodeId: Long, entry: Long, source: Long, owner: Long, number: Float, at: Long, ownerTitle: String = "Фрирен") = HistoryRow(
        episode = EpisodeEntity(id = episodeId, animeId = entry, url = "/e/$episodeId", name = "Серия ${number.toInt()}", episodeNumber = number, lastWatchedAt = at),
        entryTitle = "entry $entry",
        entryCover = null,
        entrySource = source,
        ownerId = owner,
        ownerTitle = ownerTitle,
        ownerCover = "cover/$owner",
        ownerSource = 0,
    )

    @Test
    fun historyMergesSourcesOfOneTitle() {
        // Entries 1 (source 10) and 2 (source 20) are the same Shikimori title 100; entry 3 is another title.
        val rows = listOf(
            row(31, entry = 3, source = 10, owner = 3, number = 1f, at = 900, ownerTitle = "Другое"),
            row(22, entry = 2, source = 20, owner = 100, number = 4f, at = 800),
            row(21, entry = 2, source = 20, owner = 100, number = 3f, at = 700),
            row(12, entry = 1, source = 10, owner = 100, number = 3f, at = 600),
            row(11, entry = 1, source = 10, owner = 100, number = 2f, at = 500),
        )
        val stats = listOf(
            EntryStats(1, total = 12, seen = 3, seenNumbers = "1.0,2.0,3.0"),
            EntryStats(2, total = 10, seen = 2, seenNumbers = "3.0,4.0"),
            EntryStats(3, total = 24, seen = 0, seenNumbers = null),
        )
        val titles = groupHistory(rows, stats)
        assertEquals(listOf(3L, 100L), titles.map { it.ownerId })
        val frieren = titles[1]
        assertEquals("Фрирен", frieren.title)
        assertEquals(22L, frieren.last.id)
        assertEquals(20L, frieren.lastSource)
        // Episode 3 was watched in both sources: it counts once.
        assertEquals(4, frieren.seen)
        assertEquals(12, frieren.total)
        assertEquals(listOf(20L, 10L), frieren.sources)
        assertEquals(listOf(2L, 1L), frieren.entryIds)
        assertEquals(0, titles[0].seen)
        assertEquals(24, titles[0].total)
    }

    private fun title(name: String, number: Float, total: Int) = HistoryTitle(
        ownerId = 1, title = "t", cover = null, coverSource = 0,
        last = EpisodeEntity(animeId = 1, url = "/e", name = name, episodeNumber = number),
        lastSource = 0, watchedAt = 0, seen = 0, total = total, sources = emptyList(), entryIds = emptyList(),
    )

    @Test
    fun episodeLineSaysWhichOfHowMany() {
        assertEquals("Серия 7 из 12", episodeLine(title("Серия 7", 7f, 12)))
        assertEquals("Серия 7 из 12", episodeLine(title("", 7f, 12)))
        assertEquals("Серия 7 из 12", episodeLine(title("Episode 07", 7f, 12)))
        assertEquals("Серия 7 из 12", episodeLine(title("7 серия", 7f, 12)))
        assertEquals("Серия 1", episodeLine(title("Ep. 1", 1f, 1)))
        assertEquals("Серия 5 из 12 · Призраки умерших", episodeLine(title("Призраки умерших", 5f, 12)))
        assertEquals("Серия 17 из 24", episodeLine(title("17", 17f, 24)))
        assertEquals("Серия 1 из 2 · Серия 10", episodeLine(title("Серия 10", 1f, 2)))
        assertEquals("Серия 7.5 из 12", episodeLine(title("Серия 7.5", 7.5f, 12)))
        assertEquals("Фильм", episodeLine(title("Фильм", -1f, 1)))
    }

    // --- Shikimori lookup for titles watched straight from a source ---

    private val frieren = CatalogAnime(id = 52991, name = "Sousou no Frieren", russian = "Провожающая в последний путь Фрирен")
    private val other = CatalogAnime(id = 1, name = "Sousou no Frieren: Marumaru no Mahou", russian = "Фрирен: мини")

    @Test
    fun pickTakesOnlyATitleWithTheSameName() {
        assertEquals(frieren, CatalogLinker.pick("Провожающая в последний путь Фрирен / Sousou no Frieren", listOf(other, frieren)))
        assertEquals(frieren, CatalogLinker.pick("Sousou no Frieren", listOf(other, frieren)))
        assertNull(CatalogLinker.pick("Магическая битва", listOf(other, frieren)))
    }

    @Test
    fun findAsksAtMostTwoQueries() = runTest {
        val asked = mutableListOf<String>()
        val hit = CatalogLinker.find("Провожающая в последний путь Фрирен / Sousou no Frieren") { q ->
            asked += q
            if (q == "Sousou no Frieren") listOf(other, frieren) else emptyList()
        }
        assertEquals(frieren, hit)
        assertEquals(2, asked.size)
        asked.clear()
        assertNull(CatalogLinker.find("Нет такого / Nothing / Third") { q -> asked += q; emptyList() })
        assertEquals(2, asked.size)
    }

    // --- Tabs ---

    @Test
    fun tabsAreNormalized() {
        assertEquals(AppTab.DEFAULT, AppTab.decode(null))
        assertEquals(AppTab.DEFAULT, AppTab.decode(""))
        assertEquals(listOf(AppTab.SEARCH, AppTab.HOME, AppTab.SETTINGS), AppTab.decode("SEARCH, HOME,BOGUS,HOME"))
        // «Другое» cannot be lost, and there are at most five tabs.
        val all = listOf(AppTab.HOME, AppTab.SEARCH, AppTab.SOURCES, AppTab.FAVORITES, AppTab.HISTORY, AppTab.SETTINGS)
        val five = AppTab.normalize(all)
        assertEquals(AppTab.MAX, five.size)
        assertEquals(AppTab.SETTINGS, five.last())
        assertEquals(listOf(AppTab.HOME, AppTab.SETTINGS), AppTab.normalize(listOf(AppTab.SETTINGS)))
        assertEquals(listOf(AppTab.SETTINGS, AppTab.HISTORY), AppTab.normalize(listOf(AppTab.SETTINGS, AppTab.HISTORY)))
        assertEquals(AppTab.encode(five), AppTab.encode(AppTab.decode(AppTab.encode(five))))
    }

    @Test
    fun addedTabGoesBeforeSettings() {
        val four = listOf(AppTab.HOME, AppTab.FAVORITES, AppTab.HISTORY, AppTab.SETTINGS)
        assertEquals(
            listOf(AppTab.HOME, AppTab.FAVORITES, AppTab.HISTORY, AppTab.SEARCH, AppTab.SETTINGS),
            withTab(four, AppTab.SEARCH),
        )
        assertEquals(listOf(AppTab.SETTINGS, AppTab.HOME, AppTab.SEARCH), withTab(listOf(AppTab.SETTINGS, AppTab.HOME), AppTab.SEARCH))
        assertEquals(AppTab.DEFAULT, withTab(AppTab.DEFAULT, AppTab.HOME))
    }

    @Test
    fun startTabFallsBackToTheFirstTab() {
        assertEquals(AppTab.HOME, AppSettings().effectiveStartTab)
        // «История» is a part of «Активность» on the default bar.
        assertEquals(AppTab.ACTIVITY, AppSettings(startTab = AppTab.HISTORY).effectiveStartTab)
        assertEquals(AppTab.HISTORY, AppSettings(tabs = listOf(AppTab.HOME, AppTab.HISTORY, AppTab.SETTINGS), startTab = AppTab.HISTORY).effectiveStartTab)
        assertEquals(AppTab.FAVORITES, AppSettings(tabs = listOf(AppTab.FAVORITES, AppTab.SETTINGS), startTab = AppTab.HOME).effectiveStartTab)
    }

    // --- Dragging rows ---

    @Test
    fun reorderStepSwapsAfterHalfARow() {
        val h = { _: Int -> 100f }
        assertEquals(listOf(1, 2, 3) to 0f, reorderStep(listOf(1, 2, 3), 1, 40f, h, 10f))
        assertEquals(listOf(2, 1, 3) to 110f, reorderStep(listOf(1, 2, 3), 1, 60f, h, 10f))
        // Far past the end (the row is kept inside the column by the caller): the last place.
        assertEquals(listOf(2, 3, 1) to 220f, reorderStep(listOf(1, 2, 3), 1, 5000f, h, 10f))
        assertEquals(listOf(3, 1, 2) to 0f, reorderStep(listOf(1, 2, 3), 3, -5000f, h, 10f))
    }
}
