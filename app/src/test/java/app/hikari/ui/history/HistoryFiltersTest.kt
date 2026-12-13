package app.hikari.ui.history

import app.hikari.data.HistorySort
import app.hikari.data.HistoryTitle
import app.hikari.data.db.EpisodeEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

class HistoryFiltersTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun title(id: Long, name: String, at: Long, seen: Int, total: Int, paused: Boolean = false, favorite: Boolean = false) =
        HistoryTitle(
            ownerId = id,
            title = name,
            cover = null,
            coverSource = 0,
            last = EpisodeEntity(
                animeId = id,
                url = "/e",
                name = "e",
                seen = !paused,
                lastPositionMs = if (paused) 300 else 1000,
                durationMs = 1000,
            ),
            lastSource = 0,
            watchedAt = at,
            seen = seen,
            total = total,
            sources = listOf(0L),
            entryIds = listOf(id),
            favorite = favorite,
        )

    private val items = listOf(
        title(1, "Наруто", now - 1000, seen = 3, total = 12, favorite = true),
        title(2, "Ван Пис", now - 3 * day, seen = 5, total = 5, paused = true),
        title(3, "Блич", now - 40 * day, seen = 10, total = 10),
    )

    private fun ids(
        query: String = "",
        progress: HistoryProgress = HistoryProgress.ALL,
        library: HistoryLibrary = HistoryLibrary.ALL,
        period: HistoryPeriod = HistoryPeriod.ALL,
        sort: HistorySort = HistorySort.RECENT,
    ) = items.historyShown(query, progress, library, period, sort, 0.9f, now, ZoneOffset.UTC).map { it.ownerId }

    @Test
    fun filters() {
        assertEquals(listOf(1L, 2L), ids(progress = HistoryProgress.LEFT))
        assertEquals(listOf(2L), ids(progress = HistoryProgress.PAUSED))
        assertEquals(listOf(3L), ids(progress = HistoryProgress.DONE))
        assertEquals(listOf(1L), ids(library = HistoryLibrary.IN_LIBRARY))
        assertEquals(listOf(2L, 3L), ids(library = HistoryLibrary.NOT_IN_LIBRARY))
        // Two groups at once: watched to the end and not in the library.
        assertEquals(listOf(3L), ids(progress = HistoryProgress.DONE, library = HistoryLibrary.NOT_IN_LIBRARY))
        assertEquals(emptyList<Long>(), ids(progress = HistoryProgress.DONE, library = HistoryLibrary.IN_LIBRARY))
    }

    @Test
    fun periods() {
        assertEquals(listOf(1L), ids(period = HistoryPeriod.TODAY))
        assertEquals(listOf(1L, 2L), ids(period = HistoryPeriod.WEEK))
        assertEquals(listOf(1L, 2L, 3L), ids(period = HistoryPeriod.ALL))
    }

    @Test
    fun sorts() {
        assertEquals(listOf(3L, 2L, 1L), ids(sort = HistorySort.OLDEST))
        assertEquals(listOf(3L, 2L, 1L), ids(sort = HistorySort.TITLE))
        assertEquals(listOf(2L, 3L, 1L), ids(sort = HistorySort.PROGRESS))
    }

    @Test
    fun search() {
        assertEquals(listOf(2L), ids(query = "ванпис"))
        assertEquals(listOf(2L), ids(query = "пис"))
        assertEquals(emptyList<Long>(), ids(query = "ванпис", progress = HistoryProgress.DONE))
    }
}
