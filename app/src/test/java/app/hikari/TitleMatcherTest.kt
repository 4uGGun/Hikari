package app.hikari

import app.hikari.player.StreamProbe
import app.hikari.search.TitleMatcher
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleMatcherTest {
    private fun key(s: String) = TitleMatcher.key(s)

    @Test
    fun normalizesSpellingAndScripts() {
        assertEquals("naruto", key("Naruto"))
        assertEquals(key("Naruto"), key("Наруто"))
        assertEquals(key("Ёлки"), key("Елки"))
        assertEquals(key("Kaguya-sama: Love is War"), key("Kaguya sama  love is war!"))
        assertEquals(key("Re:Zero kara Hajimeru Isekai Seikatsu"), key("ReZero Kara Hajimeru Isekai Seikatsu"))
        assertEquals(key("Hunter × Hunter (2011)"), key("Hunter x Hunter"))
        assertEquals("fatestaynight", key("Fate/stay night"))
        assertEquals(key("The Promised Neverland"), key("Promised Neverland"))
        assertEquals(key("Магическая битва [1-24 из 24]"), key("Магическая битва"))
    }

    @Test
    fun unifiesSeasons() {
        val s2 = "jujutsukaisen#s2"
        assertEquals(s2, key("Jujutsu Kaisen 2nd Season"))
        assertEquals(s2, key("Jujutsu Kaisen Season 2"))
        assertEquals(s2, key("Jujutsu Kaisen II"))
        assertEquals(s2, key("Jujutsu Kaisen 2"))
        assertEquals(s2, key("Jujutsu Kaisen [TV-2]"))
        assertEquals("magicheskayabitva#s2", key("Магическая битва 2 сезон"))
        assertEquals("magicheskayabitva#s2", key("Магическая битва: второй сезон"))
        assertEquals("magicheskayabitva#s2", key("Магическая битва [ТВ-2]"))
        assertEquals("jujutsukaisen", key("Jujutsu Kaisen Season 1"))
        assertNotEquals(key("Jujutsu Kaisen"), key("Jujutsu Kaisen 2nd Season"))
    }

    @Test
    fun keepsNumbersThatAreNames() {
        assertEquals("kaijuno8", key("Kaiju No. 8"))
        assertEquals("mobpsycho100", key("Mob Psycho 100"))
        assertEquals("86", key("86"))
        assertEquals("jujutsukaisen0", key("Jujutsu Kaisen 0"))
        assertNull(key("K"))
    }

    @Test
    fun alternativeNamesShareTheSeason() {
        val keys = TitleMatcher.keys("Магическая битва 2 / Jujutsu Kaisen")
        assertEquals(setOf("magicheskayabitva#s2", "jujutsukaisen#s2"), keys)
        assertEquals(setOf("magicheskayabitva", "jujutsukaisen"), TitleMatcher.keys("Магическая битва / Jujutsu Kaisen"))
    }

    @Test
    fun groupsAcrossSources() {
        val results = listOf(
            1L to listOf("Магическая битва / Jujutsu Kaisen", "Магическая битва 2"),
            2L to listOf("Jujutsu Kaisen", "Jujutsu Kaisen 2nd Season", "Jujutsu Kaisen 0"),
            3L to listOf("Магическая битва", "Магическая битва"),
        )
        val groups = TitleMatcher.group(results, "магическая битва", title = { it }, id = { it })
        val first = groups.first()
        assertEquals(3, first.sourceCount)
        assertEquals("Магическая битва / Jujutsu Kaisen", first.first.title)
        // The duplicate from source 3 is dropped, the rest keep their own cards.
        assertEquals(3, first.hits.size)
        assertEquals(4, groups.size)
        assertEquals(groups.map { it.id }.toSet().size, groups.size)
        // Exact matches of the query come before unrelated titles.
        assertEquals("Магическая битва 2", groups[1].first.title)
        assertTrue(groups.last().first.title.startsWith("Jujutsu Kaisen"))
    }

    @Test
    fun streamProbeClassification() {
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamProbe.guessMime("https://cdn.example/v/master.m3u8?token=1"))
        assertEquals(MimeTypes.APPLICATION_MPD, StreamProbe.guessMime("https://cdn.example/v/manifest.mpd"))
        assertEquals(MimeTypes.VIDEO_MP4, StreamProbe.guessMime("https://cdn.example/v/720.mp4"))
        assertNull(StreamProbe.guessMime("https://cdn.example/play?id=42"))

        assertEquals(StreamProbe.Result.Playable(MimeTypes.APPLICATION_M3U8), StreamProbe.classify("text/plain", "#EXTM3U\n#EXT-X-VERSION:3"))
        assertEquals(StreamProbe.Result.Playable(MimeTypes.APPLICATION_M3U8), StreamProbe.classify("application/vnd.apple.mpegurl", ""))
        assertEquals(StreamProbe.Result.Playable(MimeTypes.APPLICATION_MPD), StreamProbe.classify("", "<?xml version=\"1.0\"?><MPD xmlns="))
        assertEquals(StreamProbe.Result.Playable(null), StreamProbe.classify("video/mp4", "\u0000\u0000\u0000 ftypisom"))
        assertTrue(StreamProbe.classify("text/html; charset=utf-8", "<!DOCTYPE html><html>") is StreamProbe.Result.Broken)
        assertTrue(StreamProbe.classify("", "<html><body>Access denied") is StreamProbe.Result.Broken)
    }
}
