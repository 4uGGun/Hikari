package app.hikari

import app.hikari.data.sortedForWatching
import app.hikari.extension.RepoApi
import app.hikari.ui.player.PlayerActivity
import app.hikari.ui.player.PlayerViewModel
import app.hikari.util.formatTime
import app.hikari.util.plural
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogicTest {
    @Test
    fun repoUrlNormalisation() {
        assertEquals("https://example.org/repo", RepoApi.normalize("https://example.org/repo/index.min.json"))
        assertEquals("https://example.org/repo", RepoApi.normalize("example.org/repo/"))
        assertEquals("https://example.org/repo", RepoApi.normalize(" https://example.org/repo/repo.json "))
        assertEquals("http://10.0.0.2:8080", RepoApi.normalize("http://10.0.0.2:8080/index.json"))
        assertNull(RepoApi.normalize("   "))
        assertNull(RepoApi.normalize("https://"))
    }

    @Test
    fun russianPlurals() {
        assertEquals("1 серия", plural(1, "серия", "серии", "серий"))
        assertEquals("3 серии", plural(3, "серия", "серии", "серий"))
        assertEquals("11 серий", plural(11, "серия", "серии", "серий"))
        assertEquals("22 серии", plural(22, "серия", "серии", "серий"))
        assertEquals("25 серий", plural(25, "серия", "серии", "серий"))
    }

    @Test
    fun timeFormatting() {
        assertEquals("0:00", formatTime(0))
        assertEquals("7:42", formatTime(462_000))
        assertEquals("1:02:03", formatTime(3_723_000))
    }

    @Test
    fun watchingOrderUsesEpisodeNumbers() {
        val shuffled = Samples.episodes().shuffled(kotlin.random.Random(1))
        assertEquals((1..12).map { it.toFloat() }, shuffled.sortedForWatching().map { it.episodeNumber })
    }

    @Test
    fun watchingOrderFallsBackToSourceOrder() {
        val eps = Samples.episodes().map { it.copy(episodeNumber = -1f) }
        // Sources list newest first, so watching order is reversed source order.
        assertEquals(eps.sortedByDescending { it.sourceOrder }.map { it.id }, eps.sortedForWatching().map { it.id })
    }

    @Test
    fun mimeGuessing() {
        assertEquals(MimeTypes.APPLICATION_M3U8, PlayerActivity.guessMime("https://cdn.example/v/master.m3u8?token=1"))
        assertEquals(MimeTypes.APPLICATION_MPD, PlayerActivity.guessMime("https://cdn.example/v/manifest.mpd"))
        assertEquals(MimeTypes.VIDEO_MP4, PlayerActivity.guessMime("https://cdn.example/v/video.mp4"))
        assertNull(PlayerActivity.guessMime("https://cdn.example/play?id=5"))
        assertEquals(MimeTypes.TEXT_SSA, PlayerActivity.subtitleMime("https://cdn.example/s/ru.ass"))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, PlayerActivity.subtitleMime("https://cdn.example/s/en.srt?x=1"))
        assertEquals(MimeTypes.TEXT_VTT, PlayerActivity.subtitleMime("https://cdn.example/sub?id=4"))
    }

    @Test
    fun subtitleLanguagePreference() {
        assertEquals("ru", PlayerActivity.guessLanguage("Русский [CR]"))
        assertEquals("en", PlayerActivity.guessLanguage("English"))
        assertNull(PlayerActivity.guessLanguage("Klingon"))
    }

    @Test
    fun episodeTitles() {
        val ep = Samples.episodes()[4]
        assertEquals("Серия 5 · Призраки умерших", PlayerViewModel.episodeTitle(ep))
        assertEquals("Серия 3 · Пролог", PlayerViewModel.episodeTitle(ep.copy(name = "Пролог", episodeNumber = 3f)))
        assertEquals("Серия 2", PlayerViewModel.episodeTitle(ep.copy(name = "", episodeNumber = 2f)))
        assertEquals("Спешл", PlayerViewModel.episodeTitle(ep.copy(name = "Спешл", episodeNumber = -1f)))
    }
}
