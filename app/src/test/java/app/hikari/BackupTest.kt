package app.hikari

import app.hikari.backup.Backup
import app.hikari.backup.BackupAnime
import app.hikari.backup.BackupEpisode
import app.hikari.backup.BackupManager
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class BackupTest {
    @Test
    fun `backup survives a round trip`() {
        val backup = Backup(
            appVersion = "1.11.0",
            createdAt = 1_700_000_000_000,
            anime = listOf(BackupAnime(id = 3, source = 7, url = "/a", title = "Frieren", favorite = true)),
            episodes = listOf(BackupEpisode(animeId = 3, url = "/a/1", name = "1", seen = true)),
            modules = listOf("https://example.org/module.json"),
        )
        assertEquals(backup, BackupManager.decode(BackupManager.encode(backup)))
    }

    @Test
    fun `foreign files are refused`() {
        for (text in listOf("""{"format":"other"}""", "not json", """{"format":"hikari-backup","version":99}""")) {
            try {
                BackupManager.decode(text)
                fail(text)
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `newer progress wins and seen stays`() {
        val e = EpisodeEntity(id = 1, animeId = 1, url = "/1", name = "1", seen = true, lastPositionMs = 100, durationMs = 1000, lastWatchedAt = 50)
        val older = BackupEpisode(animeId = 9, url = "/1", name = "1", seen = false, lastPositionMs = 900, lastWatchedAt = 10)
        assertEquals(e, BackupManager.mergeProgress(e, older))
        val newer = BackupEpisode(animeId = 9, url = "/1", name = "1", seen = false, lastPositionMs = 700, durationMs = 1400, lastWatchedAt = 90)
        val merged = BackupManager.mergeProgress(e, newer)
        assertTrue(merged.seen)
        assertEquals(700, merged.lastPositionMs)
        assertEquals(1400, merged.durationMs)
        assertEquals(90, merged.lastWatchedAt)
    }

    @Test
    fun `favourites, history and their links are kept`() {
        val all = listOf(
            AnimeEntity(id = 1, source = 1, url = "/fav", title = "fav", favorite = true, catalogId = 5),
            AnimeEntity(id = 2, source = 1, url = "/watched", title = "watched"),
            AnimeEntity(id = 3, source = 1, url = "/browsed", title = "browsed"),
            AnimeEntity(id = 5, source = 0, url = "/animes/1", title = "catalog", linkedAnimeId = 6),
            AnimeEntity(id = 6, source = 2, url = "/linked", title = "linked", catalogId = 5),
        )
        val episodes = listOf(EpisodeEntity(animeId = 2, url = "/w/1", name = "1", lastWatchedAt = 1))
        val ids = BackupManager.selectAnime(all, episodes)
        assertEquals(setOf(1L, 2L, 5L, 6L), ids)
        assertFalse(3L in ids)
    }

    @Test
    fun `only the newest automatic copies are kept`() {
        val names = (1..9).map { "${BackupManager.AUTO_PREFIX}2026-11-0$it.json" } + "hikari-backup-2026-01-01.json"
        val old = BackupManager.autoCopiesToDelete(names, 7)
        assertEquals(listOf("${BackupManager.AUTO_PREFIX}2026-11-02.json", "${BackupManager.AUTO_PREFIX}2026-11-01.json"), old)
    }
}
