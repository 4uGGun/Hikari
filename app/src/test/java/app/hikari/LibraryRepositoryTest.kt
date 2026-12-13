package app.hikari

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.data.LibraryRepository
import app.hikari.data.db.HikariDatabase
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import app.hikari.catalog.Shikimori
import app.hikari.data.observeHistoryTitles
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class LibraryRepositoryTest {
    private lateinit var db: HikariDatabase
    private lateinit var repo: LibraryRepository

    @Before
    fun setUp() {
        db = HikariDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repo = LibraryRepository(db)
    }

    @After
    fun tearDown() = db.close()

    private fun ep(n: Int, url: String = "/e/$n") = SEpisode.create().apply {
        this.url = url
        name = "Episode $n"
        episode_number = n.toFloat()
    }

    private fun remoteAnime() = SAnime.create().apply {
        url = "/a/1"
        title = "Test"
    }

    @Test
    fun insertsAnimeOnce() = runTest {
        val a = repo.getOrInsert(10, remoteAnime())
        val b = repo.getOrInsert(10, remoteAnime())
        assertEquals(a, b)
    }

    @Test
    fun syncKeepsProgressAndCountsNewEpisodes() = runTest {
        val id = repo.getOrInsert(10, remoteAnime())
        assertEquals(0, repo.syncEpisodes(id, listOf(ep(2), ep(1))))
        val first = repo.episodeDao.forAnime(id).first { it.episodeNumber == 1f }
        repo.saveProgress(first.id, 60_000, 1_200_000, markSeen = false)

        // A new episode appears and episode 1 is re-uploaded under a different url.
        val added = repo.syncEpisodes(id, listOf(ep(3), ep(2), ep(1, url = "/e/1-v2")))
        assertEquals(1, added)
        val list = repo.episodeDao.forAnime(id)
        assertEquals(3, list.size)
        val reuploaded = list.first { it.episodeNumber == 1f }
        assertEquals("/e/1-v2", reuploaded.url)
        assertEquals(60_000, reuploaded.lastPositionMs)
    }

    @Test
    fun progressMarksSeenAndNeverUnmarks() = runTest {
        val id = repo.getOrInsert(10, remoteAnime())
        repo.syncEpisodes(id, listOf(ep(1)))
        val e = repo.episodeDao.forAnime(id).single()
        repo.saveProgress(e.id, 1_150_000, 1_200_000, markSeen = true)
        assertTrue(repo.episodeDao.get(e.id)!!.seen)
        repo.saveProgress(e.id, 10_000, 1_200_000, markSeen = false)
        val after = repo.episodeDao.get(e.id)!!
        assertTrue(after.seen)
        assertEquals(10_000, after.lastPositionMs)
    }

    @Test
    fun historyCanCorrectSeenStateAndResetProgress() = runTest {
        val id = repo.getOrInsert(10, remoteAnime())
        repo.syncEpisodes(id, listOf(ep(1)))
        val episode = repo.episodeDao.forAnime(id).single()
        repo.saveProgress(episode.id, 90_000, 1_200_000, markSeen = false)

        repo.setSeen(listOf(episode.id), true)
        assertTrue(repo.episodeDao.get(episode.id)!!.seen)

        repo.setSeen(listOf(episode.id), false)
        val unseen = repo.episodeDao.get(episode.id)!!
        assertTrue(!unseen.seen)
        assertEquals(0, unseen.lastPositionMs)

        repo.episodeDao.updateProgress(
            id = episode.id,
            positionMs = 0,
            durationMs = unseen.durationMs,
            watchedAt = unseen.lastWatchedAt,
            seen = false,
        )
        val reset = repo.episodeDao.get(episode.id)!!
        assertTrue(!reset.seen)
        assertEquals(0, reset.lastPositionMs)
        assertEquals(1_200_000, reset.durationMs)
    }

    private fun anime(url: String, title: String) = SAnime.create().apply {
        this.url = url
        this.title = title
    }

    private suspend fun watch(animeId: Long, number: Int, seen: Boolean) {
        val e = repo.episodeDao.forAnime(animeId).first { it.episodeNumber == number.toFloat() }
        repo.saveProgress(e.id, if (seen) 1_190_000 else 300_000, 1_200_000, markSeen = seen)
        // Distinct watch times.
        Thread.sleep(3)
    }

    @Test
    fun historyIsByTitleAcrossSources() = runTest {
        val catalog = repo.getOrInsert(Shikimori.SOURCE_ID, anime("/animes/52991", "Провожающая в последний путь Фрирен"))
        val a = repo.getOrInsert(10, anime("/a/1", "Фрирен (A)"))
        val b = repo.getOrInsert(20, anime("/b/1", "Frieren (B)"))
        val other = repo.getOrInsert(10, anime("/a/2", "Другое"))
        repo.syncEpisodes(a, (1..12).map { ep(it) })
        repo.syncEpisodes(b, (1..10).map { ep(it) })
        repo.syncEpisodes(other, (1..3).map { ep(it) })
        // A is chosen on the Shikimori page; B was found for it later.
        repo.link(catalog, a)
        repo.animeDao.setCatalogIfMissing(b, catalog)

        watch(a, 1, seen = true)
        watch(a, 2, seen = true)
        watch(b, 2, seen = true)
        watch(b, 3, seen = false)
        watch(other, 1, seen = false)

        val titles = repo.observeHistoryTitles().first()
        assertEquals(listOf(other, catalog), titles.map { it.ownerId })
        val frieren = titles[1]
        assertEquals("Провожающая в последний путь Фрирен", frieren.title)
        assertEquals(3f, frieren.last.episodeNumber)
        assertEquals(20L, frieren.lastSource)
        // Episode 2 was seen in both sources: it counts once.
        assertEquals(2, frieren.seen)
        assertEquals(12, frieren.total)
        assertEquals(listOf(20L, 10L), frieren.sources)

        // Removing the title clears it in every source.
        repo.episodeDao.removeEntriesFromHistory(frieren.entryIds)
        assertEquals(listOf(other), repo.observeHistoryTitles().first().map { it.ownerId })
    }

    @Test
    fun newEpisodesOfFavouritesShowUpInUpdates() = runTest {
        val page = repo.getOrInsert(Shikimori.SOURCE_ID, SAnime.create().apply { url = "/animes/1"; title = "Фрирен" })
        val entry = repo.getOrInsert(10, remoteAnime())
        repo.link(page, entry)
        repo.setFavorite(page, true)
        // The first fetch is the title as it was: nothing new yet.
        repo.syncEpisodes(entry, listOf(ep(1), ep(2)))
        assertTrue(repo.episodeDao.observeUpdates(0, 100).first().isEmpty())
        assertEquals(0, repo.episodeDao.observeUpdatesCount(0).first())

        repo.syncEpisodes(entry, listOf(ep(1), ep(2), ep(3)))
        val row = repo.episodeDao.observeUpdates(0, 100).first().single()
        assertEquals(3f, row.episode.episodeNumber)
        assertEquals(page, row.ownerId)
        assertEquals("Фрирен", row.ownerTitle)
        assertEquals(10L, row.entrySource)
        assertEquals(1, repo.episodeDao.observeUpdatesCount(0).first())
        assertEquals(0, repo.episodeDao.observeUpdatesCount(System.currentTimeMillis() + 60_000).first())

        // Watched: still in the list, no longer in the badge.
        repo.setSeen(listOf(row.episode.id), true)
        assertEquals(1, repo.episodeDao.observeUpdates(0, 100).first().size)
        assertEquals(0, repo.episodeDao.observeUpdatesCount(0).first())

        // The history knows the page is a favourite.
        repo.saveProgress(row.episode.id, 60_000, 1_200_000, markSeen = false)
        assertTrue(repo.observeHistoryTitles().first().single().favorite)

        repo.setFavorite(page, false)
        assertTrue(repo.episodeDao.observeUpdates(0, 100).first().isEmpty())
        assertTrue(!repo.observeHistoryTitles().first().single().favorite)
    }
}
