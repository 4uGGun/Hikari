package app.hikari.catalog

import app.hikari.data.HistoryTitle
import app.hikari.data.db.AnimeCategoryEntity
import app.hikari.data.db.CategoryEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.details.markRelated
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FranchiseTest {
    /** The answer of shikimori.rip for Frieren (52991), with a crossover added through a shared character. */
    private val frieren = """
        {"links":[
          {"id":1,"source_id":59978,"target_id":52991,"relation":"prequel"},
          {"id":2,"source_id":59978,"target_id":63816,"relation":"sequel"},
          {"id":3,"source_id":56885,"target_id":52991,"relation":"parent_story"},
          {"id":4,"source_id":58313,"target_id":52991,"relation":"other"},
          {"id":5,"source_id":58313,"target_id":60462,"relation":"other"},
          {"id":6,"source_id":56805,"target_id":52991,"relation":"other"},
          {"id":7,"source_id":52991,"target_id":59978,"relation":"sequel"},
          {"id":8,"source_id":52991,"target_id":56885,"relation":"side_story"},
          {"id":9,"source_id":52991,"target_id":56805,"relation":"other"},
          {"id":10,"source_id":63816,"target_id":59978,"relation":"prequel"},
          {"id":11,"source_id":52991,"target_id":11111,"relation":"character"}
        ],"nodes":[],"current_id":52991}
    """.trimIndent()

    @Test
    fun franchiseKeepsTheStoryOnly() {
        val graph = Franchise.parse(Json.parseToJsonElement(frieren).jsonObject, 52991)!!
        // The title, its sequel and side story, and the sequel of the sequel — no clips, no crossovers.
        assertEquals(setOf(52991L, 59978L, 56885L, 63816L), graph.keys)
        assertNull(graph[52991])
        assertEquals("sequel", graph[59978])
        assertEquals("side_story", graph[56885])
        // Not linked to Frieren directly: no relation of its own.
        assertNull(graph[63816])
        assertNull(Franchise.parse(Json.parseToJsonElement("""{"error":"404"}""").jsonObject, 1))
    }

    @Test
    fun orderedByAiring() {
        fun item(id: Long, aired: String?) = RelatedAnime(CatalogAnime(id, "A$id"), aired = aired)
        val ordered = Franchise.order(listOf(item(3, null), item(2, "2026-01-16"), item(1, "2023-09-29"), item(4, "2023-10-11")))
        assertEquals(listOf(1L, 4L, 2L, 3L), ordered.map { it.anime.id })
        assertEquals("Продолжение", RelatedAnime(CatalogAnime(1, "A"), relation = "sequel").relationTitle)
    }

    @Test
    fun badgesSayWhatTheTitleIs() {
        fun item(kind: String?, relation: String? = null, current: Boolean = false) =
            RelatedAnime(CatalogAnime(1, "A", kind = kind), relation = relation, current = current)
        assertEquals("Сейчас", Franchise.badge(item("tv", current = true), before = false))
        assertEquals("Приквел", Franchise.badge(item("tv"), before = true))
        assertEquals("Сиквел", Franchise.badge(item("tv"), before = false))
        assertEquals("Сиквел", Franchise.badge(item("tv", "sequel"), before = true))
        assertEquals("Фильм", Franchise.badge(item("movie", "sequel"), before = false))
        assertEquals("OVA", Franchise.badge(item("ova", "side_story"), before = false))
        assertEquals("ONA", Franchise.badge(item("ona"), before = false))
        assertEquals("Спешл", Franchise.badge(item("special"), before = true))
        assertEquals("Другая версия", Franchise.badge(item("tv", "alternative_version"), before = true))
    }

    @Test
    fun watchedMarks() {
        val season1 = RelatedAnime(CatalogAnime(52991, "S1", episodes = 28), current = true)
        val season2 = RelatedAnime(CatalogAnime(59978, "S2", episodes = 12), relation = "sequel")
        val side = RelatedAnime(CatalogAnime(56885, "Side", episodes = 6), relation = "side_story")
        val movie = RelatedAnime(CatalogAnime(63816, "Movie", episodes = 1))
        val episode = EpisodeEntity(id = 1, animeId = 100, url = "/e/1", name = "1")
        fun history(owner: Long, seen: Int, total: Int) = HistoryTitle(
            ownerId = owner, title = "", cover = null, coverSource = 0, last = episode, lastSource = 0, watchedAt = 1,
            seen = seen, total = total, sources = emptyList(), entryIds = emptyList(),
        )
        val marks = markRelated(
            items = listOf(season1, season2, side, movie),
            localIds = mapOf(52991L to 10L, 59978L to 20L, 56885L to 30L),
            history = listOf(history(10, 28, 28), history(20, 3, 12)),
            links = listOf(AnimeCategoryEntity(30, 1)),
            lists = listOf(CategoryEntity(id = 1, name = "Запланировано", status = "planned")),
        )
        assertTrue(marks[0].watched)
        assertEquals("Просмотрено", marks[0].mark)
        assertFalse(marks[1].watched)
        assertEquals("3 из 12", marks[1].mark)
        assertEquals("Запланировано", marks[2].mark)
        assertNull(marks[3].mark)
        // «Просмотрено» on Shikimori counts even without the episodes in Hikari.
        val completed = markRelated(
            listOf(movie), mapOf(63816L to 40L), emptyList(),
            listOf(AnimeCategoryEntity(40, 2)), listOf(CategoryEntity(id = 2, name = "Просмотрено", status = "completed")),
        )
        assertTrue(completed.single().watched)
    }
}
