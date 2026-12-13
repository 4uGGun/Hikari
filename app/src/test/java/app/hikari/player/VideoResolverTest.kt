package app.hikari.player

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VideoResolverTest {
    /** Implements the interface directly, like Sora modules: the compiler adds `getHosterList` bridges. */
    private class DirectSource : AnimeSource {
        override val id = 1L
        override val name = "Direct"
        override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
        override suspend fun getVideoList(episode: SEpisode): List<Video> =
            listOf(Video("https://cdn.example/1.m3u8", "1080p", 1080))
    }

    @Test
    fun sourcesWithoutHostersStillGetTheirVideos() = runBlocking {
        // Used to fail with "Not used": the bridge looked like hoster support.
        val hosters = VideoResolver.hosters(DirectSource(), SEpisode.create())
        assertEquals(1, hosters.size)
        assertEquals("https://cdn.example/1.m3u8", hosters.single().videoList!!.single().videoUrl)
        assertFalse(VideoResolver.hasHosters(DirectSource()))
    }
}
