package app.hikari.sources

import app.hikari.player.VideoChoices
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.ChapterType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HikariSourceTest {
    private val manifest = HikariManifest(
        id = "org.example.demo", name = "Demo", version = 1, apiVersion = 1, lang = "ru",
        domains = listOf("cdn.example.org"),
    )

    @Test
    fun searchDetailsEpisodesAndStreamsUseStableOpaqueIdentifiers() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        val source = HikariSource(manifest, HikariNetwork(manifest.domains.toSet())) { method, args ->
            calls += method to args
            when (method) {
                "search" -> """{"items":[{"id":"show:42","title":"Demo"}],"hasNext":true}"""
                "details" -> """{"title":"Demo","description":"Story","poster":"https://cdn.example.org/cover.jpg"}"""
                "episodes" -> """[{"id":"sub/one","number":1.5,"title":"Special"}]"""
                "streams" -> """[{
                    "url":"https://cdn.example.org/video.mp4","dub":"Studio HD","height":720,
                    "subtitles":[{"url":"https://cdn.example.org/ru.vtt","name":"Русские"}],
                    "timestamps":[{"start":2,"end":12,"type":"opening"}]
                }]"""
                else -> error(method)
            }
        }

        val page = source.getSearchAnime(1, "demo", AnimeFilterList())
        assertEquals(true, page.hasNextPage)
        val anime = source.getAnimeDetails(page.animes.single())
        assertEquals("show:42", anime.url)
        assertEquals("Story", anime.description)
        val episode = source.getEpisodeList(anime).single()
        assertEquals("sub/one", episode.url)
        assertEquals(1.5f, episode.episode_number, 0f)
        val video = source.getVideoList(episode).single()
        assertEquals(720, video.resolution)
        assertEquals("Русские", video.subtitleTracks.single().lang)
        assertEquals(ChapterType.Opening, video.timestamps.single().type)
        assertEquals("Studio HD", VideoChoices.of(listOf("Видео" to listOf(video))).dubs.single().name)
        assertEquals(listOf(
            "search" to """{"query":"demo","page":1}""",
            "details" to """{"id":"show:42"}""",
            "episodes" to """{"id":"show:42"}""",
            "streams" to """{"id":"sub/one"}""",
        ), calls)
    }

    @Test
    fun streamListDoesNotExposeTorrentsToThePlayer() = runBlocking {
        val source = HikariSource(manifest, HikariNetwork(manifest.domains.toSet())) { method, _ ->
            check(method == "streams")
            """[
                {"url":"magnet:?xt=urn:btih:fixture"},
                {"url":"https://cdn.example.org/episode.ToRrEnT?download=1"},
                {"url":"https://cdn.example.org/episode.m3u8"}
            ]"""
        }
        val episode = eu.kanade.tachiyomi.animesource.model.SEpisode.create().apply { url = "one" }
        assertEquals(listOf("https://cdn.example.org/episode.m3u8"), source.getVideoList(episode).map { it.videoUrl })
    }

    @Test
    fun skipsUndeclaredMediaAndCoverUrls() = runBlocking {
        val source = HikariSource(manifest, HikariNetwork(manifest.domains.toSet())) { method, _ ->
            when (method) {
                "search" -> """{"items":[{"id":"a","title":"Demo","poster":"https://elsewhere.example.org/a.jpg"}]}"""
                "episodes" -> """[{"id":"one","number":1}]"""
                "streams" -> """[
                    {"url":"file:///sdcard/demo.mp4"},
                    {"url":"https://elsewhere.example.org/video.mp4"},
                    {"url":"https://cdn.example.org/video.mp4","subtitles":[{"url":"https://elsewhere.example.org/ru.vtt","name":"ru"}]}
                ]"""
                else -> error(method)
            }
        }
        val anime = source.getSearchAnime(1, "demo", AnimeFilterList()).animes.single()
        assertNull(anime.thumbnail_url)
        val video = source.getVideoList(source.getEpisodeList(anime).single()).single()
        assertEquals("https://cdn.example.org/video.mp4", video.videoUrl)
        assertEquals(emptyList<Any>(), video.subtitleTracks)
    }
}
