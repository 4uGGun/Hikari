package app.hikari

import app.hikari.catalog.ExternalCatalogs
import app.hikari.data.InfoSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages and answers of MyAnimeList and Kitsu as they came from the sites. */
class ExternalSitesTest {
    private fun resource(name: String): String = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun malPageGivesScoreDescriptionAndGenres() {
        val info = ExternalCatalogs.parseMalPage(resource("mal_52991.html"), "https://myanimelist.net/anime/52991")
        assertNotNull(info)
        info!!
        assertEquals(InfoSource.MAL, info.source)
        val score = info.score!!
        assertTrue("score $score", score in 8.0..10.0)
        assertTrue(info.description!!.length > 100)
        assertTrue(info.description!!.none { it == '<' })
        assertTrue(info.genres.toString(), "Adventure" in info.genres || "Fantasy" in info.genres)
        assertTrue(info.studios.toString(), info.studios.any { "Madhouse" in it })
        assertEquals(28, info.episodes)
        assertNotNull(info.title)
    }

    @Test
    fun notATitlePageGivesNothing() {
        assertNull(ExternalCatalogs.parseMalPage("<html><body>Not found</body></html>", "x"))
    }

    @Test
    fun kitsuEpisodesGiveAFrameForEveryNumber() {
        val root = Json.parseToJsonElement(resource("kitsu_episodes.json")) as JsonObject
        val frames = ExternalCatalogs.parseKitsuFrames(root["data"] as JsonArray)
        assertEquals((1..20).toList(), frames.keys.sorted())
        assertTrue(frames.values.all { it.startsWith("https://") })
    }
}
