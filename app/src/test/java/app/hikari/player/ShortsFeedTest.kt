package app.hikari.player

import app.hikari.extension.InstalledExtension
import app.hikari.source.SourceManager
import app.hikari.source.StubSource
import app.hikari.sources.HikariManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ShortsFeedTest {
    @Test
    fun pinned_sources_do_not_cluster_unrelated_titles_at_the_top() {
        val candidates = listOf(
            ShortsCandidate(sourceId = 20, animeId = 2, episodeId = 21, titleId = 200),
            ShortsCandidate(sourceId = 10, animeId = 1, episodeId = 11, titleId = 100),
            ShortsCandidate(sourceId = 30, animeId = 3, episodeId = 31, titleId = 300),
        )

        val firsts = (1..25).map { seed ->
            ShortsFeed.orderCandidates(candidates, pinnedSourceIds = listOf(10, 20), random = Random(seed))
                .first().sourceId
        }
        assertEquals(setOf(10L, 20L, 30L), firsts.toSet())
    }

    @Test
    fun pool_contains_one_random_episode_per_anime_and_first_batch_is_five_anime() {
        val candidates = (1L..8L).flatMap { animeId ->
            listOf(
                ShortsCandidate(sourceId = 1, animeId = animeId, episodeId = animeId * 10, titleId = animeId),
                ShortsCandidate(sourceId = 1, animeId = animeId, episodeId = animeId * 10 + 1, titleId = animeId),
            )
        }

        val ordered = ShortsFeed.orderCandidates(candidates, pinnedSourceIds = emptyList(), random = Random(2))
        val firstQueue = ordered.take(ShortsFeed.QUEUE_SIZE)

        assertEquals(8, ordered.size)
        assertEquals(ShortsFeed.QUEUE_SIZE, firstQueue.size)
        assertEquals(8, ordered.map { it.titleId }.distinct().size)
        assertTrue(ordered.all { it.episodeId == it.animeId * 10L || it.episodeId == it.animeId * 10L + 1 })
    }

    @Test
    fun infinite_feed_cycle_shuffles_pool_and_avoids_repeating_boundary_title() {
        val pool = (1L..4L).map { animeId ->
            ShortsEpisode(animeId = animeId, episodeId = animeId * 10, libraryAnimeId = animeId)
        }

        val cycle = ShortsFeed.nextCycle(pool, previousTitleId = 1L, random = Random(1))

        assertEquals(pool.map { it.libraryAnimeId }.toSet(), cycle.map { it.libraryAnimeId }.toSet())
        assertEquals(pool.size, cycle.size)
        assertTrue(cycle.first().libraryAnimeId != 1L)
    }

    @Test
    fun single_anime_pool_can_keep_looping_without_dropping_its_only_item() {
        val only = ShortsEpisode(animeId = 1, episodeId = 10, libraryAnimeId = 1)

        assertEquals(listOf(only), ShortsFeed.nextCycle(listOf(only), previousTitleId = 1L, random = Random(1)))
    }

    @Test
    fun linked_source_copies_of_a_title_are_deduplicated_using_pinned_priority() {
        val candidates = listOf(
            ShortsCandidate(sourceId = 2, animeId = 20, episodeId = 201, titleId = 100),
            ShortsCandidate(sourceId = 1, animeId = 10, episodeId = 101, titleId = 100),
            ShortsCandidate(sourceId = 3, animeId = 30, episodeId = 301, titleId = 200),
        )

        val ordered = ShortsFeed.orderCandidates(candidates, pinnedSourceIds = listOf(1, 2), random = Random(0))

        assertEquals(2, ordered.size)
        assertEquals(10L, ordered.single { it.titleId == 100L }.animeId)
        assertEquals(setOf(100L, 200L), ordered.map { it.titleId }.toSet())
    }

    @Test
    fun catalogue_identity_deduplicates_distinct_cached_copies_and_avoids_boundary_repeat() {
        val first = ShortsEpisode(animeId = 1, episodeId = 10, libraryAnimeId = 101, catalogMalId = 11)
        val duplicate = ShortsEpisode(animeId = 2, episodeId = 20, libraryAnimeId = 202, catalogMalId = 11)
        val different = ShortsEpisode(animeId = 3, episodeId = 30, libraryAnimeId = 303, catalogMalId = 33)
        val actual = ShortsFeed.nextCycle(listOf(first, duplicate, different), 202, Random(2), previousCatalogId = 11)
        assertEquals(listOf(different, first), actual)
    }

    @Test
    fun hikari_torrent_manifests_and_bundled_torrent_extension_are_excluded() {
        val source = StubSource(1)
        val torrentManifest = SourceManager.Entry(
            source = source,
            hikari = HikariManifest(
                id = "test.torrents",
                name = "Torrents",
                version = 1,
                apiVersion = 1,
                lang = "ru",
                torrents = true,
            ),
        )
        val torrentExtension = SourceManager.Entry(
            source = source,
            extension = InstalledExtension(
                name = "Торрент-трекеры",
                pkgName = "com.example.extensions.torrenttracker",
                versionName = "1",
                versionCode = 1,
                libVersion = 1.0,
                lang = "ru",
                isNsfw = false,
                sources = listOf(source),
                icon = null,
                isShared = false,
                signatureHash = "",
            ),
        )
        val ordinarySource = SourceManager.Entry(source = source)

        assertTrue(ShortsFeed.isTorrentSource(torrentManifest))
        assertTrue(ShortsFeed.isTorrentSource(torrentExtension))
        assertFalse(ShortsFeed.isTorrentSource(ordinarySource))
    }

    @Test
    fun torrent_and_torrserver_episode_references_are_rejected() {
        assertTrue(ShortsFeed.isTorrentReference("magnet:?xt=urn:btih:0123456789abcdef"))
        assertTrue(ShortsFeed.isTorrentReference("https://tracker.example/release.torrent?download=1"))
        assertTrue(ShortsFeed.isTorrentReference("hikari-torrent:source-id"))
        assertTrue(ShortsFeed.isTorrentReference("http://127.0.0.1:8090/stream/file.mkv?link=hash&play"))
        assertFalse(ShortsFeed.isTorrentReference("https://video.example/episode/1/master.m3u8"))
    }
}
