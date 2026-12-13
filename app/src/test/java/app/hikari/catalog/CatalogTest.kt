package app.hikari.catalog

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    private val frieren = CatalogAnime(
        id = 52991,
        name = "Sousou no Frieren",
        russian = "Провожающая в последний путь Фрирен",
        english = "Frieren: Beyond Journey's End",
        japanese = "葬送のフリーレン",
        synonyms = listOf("Frieren at the Funeral"),
        kind = "tv",
        status = "released",
        episodes = 28,
    )

    // A trimmed answer of shikimori.rip (posters are relative there, absolute on shikimori.io).
    private val response = """
        {"id":"52991","name":"Sousou no Frieren","russian":"Провожающая в последний путь Фрирен","licenseNameRu":null,
         "english":"Frieren: Beyond Journey's End","japanese":"葬送のフリーレン","synonyms":["Frieren at the Funeral",""],
         "kind":"tv","score":9.28,"status":"ongoing","episodes":28,"episodesAired":9,"airedOn":{"year":2023},
         "season":"fall_2023","nextEpisodeAt":"2026-11-07T18:00:00+03:00",
         "poster":{"mainUrl":"/uploads/poster/animes/52991/main.webp","main2xUrl":"https://shikimori.io/uploads/poster/animes/52991/main_2x.webp"},
         "duration":24,"genres":[{"russian":"Приключения","kind":"genre"},{"russian":"Фэнтези","kind":"genre"}],
         "studios":[{"name":"Madhouse"}],
         "description":"Отряд героя [character=186854]Химмеля[/character] вернулся домой.\r\n\r\n\r\n\r\n[[Фрирен]] — эльфийка. [i]Курсив[/i]"}
    """.trimIndent()

    @Test
    fun parsesAnime() {
        val a = Shikimori.parseAnime(Json.parseToJsonElement(response).jsonObject, "shikimori.rip")!!
        assertEquals(52991L, a.id)
        assertEquals("Провожающая в последний путь Фрирен", a.title)
        assertEquals("Sousou no Frieren", a.originalTitle)
        assertNull(a.licenseNameRu)
        assertEquals(listOf("Frieren at the Funeral"), a.synonyms)
        assertEquals(2023, a.year)
        assertEquals("https://shikimori.rip/uploads/poster/animes/52991/main.webp", a.poster)
        assertEquals("https://shikimori.io/uploads/poster/animes/52991/main_2x.webp", a.posterLarge)
        assertEquals(listOf("Приключения", "Фэнтези"), a.genres)
        assertEquals(listOf("Madhouse"), a.studios)
        assertEquals("9.3", a.scoreText)
        assertEquals("9 из 28 эп.", a.episodesText)
        assertEquals("Сериал · 2023", a.kindAndYear)
        assertEquals("Онгоинг", a.statusTitle)
        assertEquals("Отряд героя Химмеля вернулся домой.\n\nФрирен — эльфийка. Курсив", a.description)
        assertEquals("/animes/52991", a.url)
        assertEquals(52991L, Shikimori.idFromUrl(a.url))
    }

    @Test
    fun skipsBrokenEntries() {
        val noName = Json.parseToJsonElement("""{"id":"1","name":"","russian":null}""").jsonObject
        assertNull(Shikimori.parseAnime(noName, "shikimori.rip"))
        val missingPoster = Json.parseToJsonElement(
            """{"id":2,"name":"X","poster":{"mainUrl":"/assets/globals/missing_main.png"}}""",
        ).jsonObject
        val a = Shikimori.parseAnime(missingPoster, "shikimori.rip")!!
        assertEquals(2L, a.id)
        assertNull(a.poster)
        assertNull(Shikimori.cleanDescription("  "))
    }

    @Test
    fun buildsListArguments() {
        val ongoing = Shikimori.listArgs(CatalogFilter(), page = 2, limit = 30, censored = true)
        assertEquals(listOf("page: 2", "limit: 30", "censored: true", "order: popularity", "status: \"ongoing\""), ongoing)

        val top = Shikimori.listArgs(
            CatalogFilter(listing = CatalogListing.TOP, kind = CatalogKind.SPECIAL, genres = setOf(10, 1), season = "2020_2025"),
            page = 1, limit = 30, censored = false,
        )
        assertTrue("order: ranked" in top)
        assertTrue("status: \"!anons\"" in top)
        assertTrue("kind: \"special,tv_special\"" in top)
        assertTrue("genre: \"1,10\"" in top)
        assertTrue("season: \"2020_2025\"" in top)

        val byName = Shikimori.listArgs(CatalogFilter(listing = CatalogListing.POPULAR, order = CatalogOrder.NAME), 1, 30, true)
        assertTrue("order: name" in byName)
        assertFalse(byName.any { it.startsWith("status") })
        assertEquals("\"Re:Zero \\\"2\\\"\"", Shikimori.quote("Re:Zero \"2\""))
    }

    @Test
    fun countsSheetFilters() {
        assertEquals(0, CatalogFilter(listing = CatalogListing.TOP).activeCount)
        val f = CatalogFilter(kind = CatalogKind.MOVIE, genres = setOf(1, 2), season = "2025", order = CatalogOrder.AIRED)
        assertEquals(5, f.activeCount)
        assertEquals(CatalogFilter(listing = f.listing), f.withoutSheetFilters())
    }

    @Test
    fun stripsSeasonFromNames() {
        assertEquals("Sousou no Frieren", CatalogMatcher.withoutSeason("Sousou no Frieren 2nd Season"))
        assertEquals("Провожающая в последний путь Фрирен", CatalogMatcher.withoutSeason("Провожающая в последний путь Фрирен 2"))
        assertEquals("Магическая битва", CatalogMatcher.withoutSeason("Магическая битва: 2 сезон"))
        assertEquals("Overlord", CatalogMatcher.withoutSeason("Overlord IV"))
        assertEquals("Shingeki no Kyojin", CatalogMatcher.withoutSeason("Shingeki no Kyojin Season 3 Part 2").let(CatalogMatcher::withoutSeason))
        assertEquals("Frieren", CatalogMatcher.withoutSeason("Frieren"))
        assertEquals("Vivy", CatalogMatcher.withoutSeason("Vivy"))
    }

    @Test
    fun buildsQueriesForTheSourceLanguage() {
        val names = CatalogMatcher.Names.of(frieren)
        assertEquals("Провожающая в последний путь Фрирен", CatalogMatcher.queries("ru", names).first())
        assertEquals("Sousou no Frieren", CatalogMatcher.queries("en", names).first())
        assertEquals(listOf("Sousou no Frieren", "Frieren: Beyond Journey's End"), CatalogMatcher.queries("all", names))

        val s2 = CatalogMatcher.Names.of(frieren.copy(name = "Sousou no Frieren 2nd Season", russian = "Провожающая в последний путь Фрирен 2", english = null))
        assertEquals(
            listOf("Провожающая в последний путь Фрирен 2", "Sousou no Frieren 2nd Season", "Провожающая в последний путь Фрирен"),
            CatalogMatcher.queries("ru", s2),
        )
    }

    @Test
    fun matchesTitlesOfSources() {
        val keys = CatalogMatcher.keys(CatalogMatcher.Names.of(frieren))
        assertTrue(CatalogMatcher.matches("Провожающая в последний путь Фрирен", keys))
        assertTrue(CatalogMatcher.matches("Frieren: Beyond Journey’s End", keys))
        assertTrue(CatalogMatcher.matches("Sousou no Frieren [ТВ-1]", keys))
        assertFalse(CatalogMatcher.matches("Sousou no Frieren 2nd Season", keys))
        assertFalse(CatalogMatcher.matches("Магическая битва", keys))

        val offline = CatalogMatcher.Names.ofTitle("Провожающая в последний путь Фрирен / Sousou no Frieren")
        assertEquals(listOf("Провожающая в последний путь Фрирен"), offline.russian)
        assertEquals(listOf("Sousou no Frieren"), offline.latin)
    }
}
