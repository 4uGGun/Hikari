package app.hikari

import app.hikari.catalog.ExternalCatalogs
import app.hikari.data.DetailsLook
import app.hikari.data.EpisodeNames
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.named
import app.hikari.ui.details.shown
import app.hikari.ui.player.PlayerViewModel
import app.hikari.util.numberedEpisodeName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The names of the episodes: the same in every source, and the number before the name when a frame took its place. */
class EpisodeNamesTest {
    private fun resource(name: String): String = javaClass.classLoader!!.getResource(name)!!.readText()

    private fun ep(n: Float, name: String, preview: String? = null) =
        EpisodeEntity(animeId = 1, url = "/e/$n/$name", name = name, episodeNumber = n, previewUrl = preview)

    private val titles = mapOf(1 to "The Journey's End", 2 to "It Didn't Have to Be Magic...")

    @Test
    fun everySourceGetsTheSameNames() {
        // Three sources name the first two episodes their own way.
        val sources = listOf(
            listOf(ep(1f, "1 серия"), ep(2f, "2 серия")),
            listOf(ep(1f, "Episode 01"), ep(2f, "Episode 02")),
            listOf(ep(1f, "Конец путешествия"), ep(2f, "Серия 2")),
        )
        val named = sources.map { list -> list.map { it.named(titles, EpisodeNames.ENGLISH).name } }
        named.forEach { assertEquals(listOf("The Journey's End", "It Didn't Have to Be Magic..."), it) }
    }

    @Test
    fun withoutATitleTheEpisodeIsSeriesN() {
        assertEquals("Серия 3", ep(3f, "Episode 3 [1080p]").named(titles, EpisodeNames.ENGLISH).name)
        assertEquals("Серия 3", ep(3f, "Третья").named(emptyMap(), EpisodeNames.ENGLISH).name)
        // A recap between episodes has no title on the sites, only its number.
        assertEquals("Серия 6.5", ep(6.5f, "Recap").named(mapOf(6 to "Six", 7 to "Seven"), EpisodeNames.ENGLISH).name)
    }

    @Test
    fun anEpisodeWithoutANumberAndTheSourceChoiceKeepTheirNames() {
        val special = ep(-1f, "Спецвыпуск")
        assertSame(special, special.named(titles, EpisodeNames.ENGLISH))
        val own = ep(1f, "1 серия")
        assertSame(own, own.named(titles, EpisodeNames.SOURCE))
    }

    @Test
    fun thePageTakesTheFrameAndTheName() {
        val shown = ep(2f, "2 серия").shown(mapOf(2 to "https://img/2.jpg"), titles, EpisodeNames.ENGLISH)
        assertEquals("https://img/2.jpg", shown.previewUrl)
        assertEquals("It Didn't Have to Be Magic...", shown.name)
    }

    @Test
    fun theNumberGoesBeforeTheNameWhenTheFrameTookItsPlace() {
        assertEquals("5. Phantoms of the Dead", numberedEpisodeName("Phantoms of the Dead", 5f))
        assertEquals("1. 10 серия", numberedEpisodeName("10 серия", 1f))
        assertEquals("6.5. Итоги", numberedEpisodeName("Итоги", 6.5f))
        // The name already starts with the number.
        assertEquals("Серия 5", numberedEpisodeName("Серия 5", 5f))
        assertEquals("5 серия. Призраки", numberedEpisodeName("5 серия. Призраки", 5f))
        assertEquals("Episode 05: Phantoms", numberedEpisodeName("Episode 05: Phantoms", 5f))
        assertEquals("Ep. 5", numberedEpisodeName("Ep. 5", 5f))
        assertEquals("05", numberedEpisodeName("05", 5f))
        // Nothing to put before an episode without a number; an empty name becomes «Серия N».
        assertEquals("Фильм", numberedEpisodeName("Фильм", -1f))
        assertEquals("Серия 4", numberedEpisodeName("  ", 4f))
    }

    @Test
    fun thePlayerShowsTheSameName() {
        val named = ep(1f, "1 серия").named(titles, EpisodeNames.ENGLISH)
        assertEquals("Серия 1 · The Journey's End", PlayerViewModel.episodeTitle(named))
        assertEquals("Серия 3", PlayerViewModel.episodeTitle(ep(3f, "Episode 3").named(titles, EpisodeNames.ENGLISH)))
    }

    @Test
    fun malListOfEpisodesGivesTheTitles() {
        // The desktop page (100 to a page): a filler mark sits in the same cell and is not a part of the title.
        assertEquals(
            mapOf(
                101 to "Showdown in a Heat Haze! Ace vs. the Gallant Scorpion!",
                102 to "Ruins and Lost Ways! Vivi, Her Friends, and the Country's Form!",
                103 to "Spiders Café at 8 o'Clock! The Enemy Leaders Gather!",
            ),
            ExternalCatalogs.parseMalEpisodeTitles(resource("mal_episodes_desktop.html")),
        )
        // The mobile page: the header row («#») is not an episode.
        assertEquals(
            mapOf(1 to "The Journey's End", 2 to "It Didn't Have to Be Magic…", 3 to "Killing Magic"),
            ExternalCatalogs.parseMalEpisodeTitles(resource("mal_episodes_mobile.html")),
        )
        assertTrue(ExternalCatalogs.parseMalEpisodeTitles("<html>Not found</html>").isEmpty())
    }

    @Test
    fun kitsuEpisodesGiveTheTitles() {
        val root = Json.parseToJsonElement(resource("kitsu_episode_titles.json")) as JsonObject
        val data = root["data"] as JsonArray
        val got = ExternalCatalogs.parseKitsuTitles(data)
        assertEquals((1..5).toList(), got.keys.sorted())
        assertEquals("The Journey's End", got[1])
        // The same answer still gives the frames.
        assertEquals((1..5).toList(), ExternalCatalogs.parseKitsuFrames(data).keys.sorted())
    }

    @Test
    fun kitsuPlaceholdersAndRomajiOnly() {
        val data = Json.parseToJsonElement(
            """
            [
              {"attributes": {"number": 1, "canonicalTitle": "Episode 1", "titles": {"en_jp": "Episode 1"}}},
              {"attributes": {"number": 2, "canonicalTitle": null, "titles": {"en_jp": "Tabi no Owari"}}},
              {"attributes": {"number": 3, "canonicalTitle": "Killing Magic", "titles": {"en_us": "Killing Magic", "en_jp": "Hito wo Korosu Mahou"}}},
              {"attributes": {"number": 4, "titles": {}}}
            ]
            """.trimIndent(),
        ) as JsonArray
        assertEquals(mapOf(2 to "Tabi no Owari", 3 to "Killing Magic"), ExternalCatalogs.parseKitsuTitles(data))
    }

    private val russian = mapOf(1 to "Конец приключений", 2 to "Дело-то вовсе не в магии!")

    @Test
    fun russianTitlesWorkTheSameWay() {
        val sources = listOf(listOf(ep(1f, "Episode 01"), ep(2f, "Episode 02"), ep(3f, "Episode 03")), listOf(ep(1f, "1 серия"), ep(2f, "2 серия"), ep(3f, "3 серия")))
        sources.forEach { list ->
            assertEquals(listOf("Конец приключений", "Дело-то вовсе не в магии!", "Серия 3"), list.map { it.named(russian, EpisodeNames.RUSSIAN).name })
        }
        assertEquals("2. Дело-то вовсе не в магии!", numberedEpisodeName(ep(2f, "x").named(russian, EpisodeNames.RUSSIAN).name, 2f))
    }

    @Test
    fun anilibriaSearchFindsTheReleaseByItsId() {
        val found = Json.parseToJsonElement(resource("anilibria_search.json")) as JsonArray
        assertEquals(9542L, ExternalCatalogs.findAnilibriaRelease(found, 52991))
        // The second season is another release with its own id, not «a similar name».
        assertEquals(10085L, ExternalCatalogs.findAnilibriaRelease(found, 59978))
        assertEquals(null, ExternalCatalogs.findAnilibriaRelease(found, 21))
    }

    @Test
    fun anilibriaReleaseGivesRussianTitlesWithoutQuotesAndCapitals() {
        val frieren = Json.parseToJsonElement(resource("anilibria_release_9542.json")) as JsonObject
        assertEquals(
            mapOf(1 to "Конец приключений", 2 to "Дело-то вовсе не в магии!", 3 to "Магия для убийства", 4 to "Пристанище душ", 5 to "Фантом"),
            ExternalCatalogs.parseAnilibriaTitles(frieren),
        )
        val jjk = Json.parseToJsonElement(resource("anilibria_release_10088.json")) as JsonObject
        assertEquals(
            mapOf(1 to "Приведение в исполнение", 2 to "Ещё раз", 3 to "О смертельной миграции", 4 to "Идеальная подготовка"),
            ExternalCatalogs.parseAnilibriaTitles(jjk),
        )
    }

    @Test
    fun anilibriaEpisodesWithoutATitleAreLeftOut() {
        val release = Json.parseToJsonElement(
            """
            {"episodes": [
              {"ordinal": 1, "name": null},
              {"ordinal": 2, "name": "Будь у меня ещё один шанс..."},
              {"ordinal": 3, "name": "  "},
              {"ordinal": 4, "name": "4 серия"},
              {"ordinal": 5.5, "name": "Итоги"},
              {"ordinal": 6, "name": "\u201eСорок два\u201c"}
            ]}
            """.trimIndent(),
        ) as JsonObject
        assertEquals(mapOf(2 to "Будь у меня ещё один шанс...", 6 to "Сорок два"), ExternalCatalogs.parseAnilibriaTitles(release))
        // Short words in capitals are left as they are.
        assertEquals("ТВ", ExternalCatalogs.cleanRussianTitle("ТВ"))
        assertEquals("Битва за НИИ", ExternalCatalogs.cleanRussianTitle("«Битва за НИИ»"))
    }

    @Test
    fun animelibSearchFindsTheAnimeByItsShikimoriPage() {
        val found = Json.parseToJsonElement(resource("animelib_search.json")) as JsonObject
        assertEquals("21371--sousou-no-frieren-anime", ExternalCatalogs.findAnimelibAnime(found, 52991))
        assertEquals("24252--sousou-no-frieren-2nd-season-anime", ExternalCatalogs.findAnimelibAnime(found, 59978))
        assertEquals(null, ExternalCatalogs.findAnimelibAnime(found, 21))
        // Shikimori pages of some titles carry a letter before the id, on any of its mirrors.
        val prefixed = Json.parseToJsonElement("""{"data":[{"slug_url":"1--x","shikimori_href":"https://shiki.one/animes/z31240"}]}""") as JsonObject
        assertEquals("1--x", ExternalCatalogs.findAnimelibAnime(prefixed, 31240))
        assertEquals(null, ExternalCatalogs.findAnimelibAnime(prefixed, 1240))
    }

    @Test
    fun animelibEpisodesGiveRussianTitles() {
        val episodes = Json.parseToJsonElement(resource("animelib_episodes_24252.json")) as JsonObject
        assertEquals(
            mapOf(1 to "Ну что, в путь?", 2 to "Герой юга", 3 to "Там, где хорошо", 4 to "Чужая родина"),
            ExternalCatalogs.parseAnimelibTitles(episodes),
        )
        val odd = Json.parseToJsonElement(
            """
            {"data": [
              {"number": "1", "name": ""},
              {"number": "2", "name": null},
              {"number": "3", "name": "«ПЕРЕД БУРЕЙ»"},
              {"number": "3.5", "name": "Итоги"},
              {"number": "4", "name": "Серия 4"},
              {"number": "5", "name": "Первый сезон", "season": "1"},
              {"number": "5", "name": "Второй сезон", "season": "2"}
            ]}
            """.trimIndent(),
        ) as JsonObject
        assertEquals(mapOf(3 to "Перед бурей", 5 to "Первый сезон"), ExternalCatalogs.parseAnimelibTitles(odd))
    }

    @Test
    fun theSiteWithMoreTitlesGivesThemAndTheOtherFillsTheGaps() {
        val lib = mapOf(1 to "Я уже привык", 2 to "Если бы у меня был ещё один шанс", 3 to "Совсем как в играх")
        val libria = mapOf(2 to "Будь у меня ещё один шанс...", 4 to "Я стану сильнее")
        assertEquals(
            mapOf(1 to "Я уже привык", 2 to "Если бы у меня был ещё один шанс", 3 to "Совсем как в играх", 4 to "Я стану сильнее"),
            ExternalCatalogs.mergeTitles(lib, libria),
        )
        assertEquals(ExternalCatalogs.mergeTitles(lib, libria), ExternalCatalogs.mergeTitles(libria, lib))
        assertEquals(libria, ExternalCatalogs.mergeTitles(emptyMap(), libria))
        assertTrue(ExternalCatalogs.mergeTitles(emptyMap(), emptyMap()).isEmpty())
    }

    @Test
    fun tmdbSearchKeepsOnlyAnimation() {
        val found = Json.parseToJsonElement(resource("tmdb_search_jjk.json")) as JsonObject
        assertEquals(listOf(95479L), ExternalCatalogs.parseTmdbSearch(found))
        val mixed = Json.parseToJsonElement("""{"results":[{"id":1,"genre_ids":[18]},{"id":2,"genre_ids":[16,35]},{"id":3}]}""") as JsonObject
        assertEquals(listOf(2L), ExternalCatalogs.parseTmdbSearch(mixed))
    }

    @Test
    fun tmdbSeasonsGluedTogetherAreSplitByTheDayTheTitleCameOut() {
        // TMDB keeps «Магическая битва» as one season of 59 episodes; Shikimori — as three titles.
        val show = Json.parseToJsonElement(resource("tmdb_show_jjk.json")) as JsonObject
        val first = ExternalCatalogs.matchTmdbEpisodes(show, java.time.LocalDate.parse("2020-10-03"), 24)!!
        assertEquals((1..24).toList(), first.titles.keys.sorted())
        assertEquals("Двуликий призрак", first.titles[1])
        assertEquals("Сообщники", first.titles[24])
        assertTrue(first.stills[1]!!.startsWith("https://image.tmdb.org/t/p/w300/"))
        // The second season starts at the 25th TMDB episode: its numbers start from 1 again.
        val second = ExternalCatalogs.matchTmdbEpisodes(show, java.time.LocalDate.parse("2023-07-06"), 23)!!
        assertEquals("Скрытый дар", second.titles[1])
        assertEquals("Скрытый дар 2", second.titles[2])
        assertEquals((1..23).toList(), second.stills.keys.sorted())
        // A day or two off (time zones) still finds it; the count unknown — to the end of the show.
        val late = ExternalCatalogs.matchTmdbEpisodes(show, java.time.LocalDate.parse("2023-07-08"), 0)!!
        assertEquals("Скрытый дар", late.titles[1])
        assertEquals(59 - 24, late.stills.size)
        // No episode came out that day: another show with a similar name.
        assertEquals(null, ExternalCatalogs.matchTmdbEpisodes(show, java.time.LocalDate.parse("2019-05-01"), 12))
    }

    @Test
    fun tmdbPlaceholdersGiveNoTitleButTheFrameStays() {
        val show = Json.parseToJsonElement(
            """{"season/1":{"episodes":[
              {"episode_number":1,"name":"Эпизод 1","air_date":"2024-01-05","still_path":"/a.jpg"},
              {"episode_number":2,"name":"ПЕРЕД БУРЕЙ","air_date":"2024-01-12","still_path":null}
            ]}}""",
        ) as JsonObject
        val got = ExternalCatalogs.matchTmdbEpisodes(show, java.time.LocalDate.parse("2024-01-05"), 12)!!
        assertEquals(mapOf(2 to "Перед бурей"), got.titles)
        assertEquals(mapOf(1 to "https://image.tmdb.org/t/p/w300/a.jpg"), got.stills)
    }

    @Test
    fun threeSitesTheBiggestGivesTheTitles() {
        val tmdb = mapOf(1 to "Двуликий призрак", 2 to "Ради себя", 3 to "Железная девушка")
        val lib = mapOf(1 to "Рёмен Сукуна", 4 to "Проклятое чрево должно умереть")
        val libria = mapOf(5 to "После дождя")
        assertEquals(
            mapOf(1 to "Двуликий призрак", 2 to "Ради себя", 3 to "Железная девушка", 4 to "Проклятое чрево должно умереть", 5 to "После дождя"),
            ExternalCatalogs.mergeTitles(tmdb, lib, libria),
        )
        // Equals: the earlier site gives the title.
        assertEquals(mapOf(1 to "TMDB"), ExternalCatalogs.mergeTitles(mapOf(1 to "TMDB"), mapOf(1 to "AnimeLib"), mapOf(1 to "AniLibria")))
    }

    @Test
    fun placeholdersAreNotTitles() {
        listOf("Серия 5", "5 серия", "Эпизод 12", "серия №3").forEach { assertFalse(it, ExternalCatalogs.isEpisodeTitle(it)) }
        listOf("Episode 12", "episode 3", "Ep. 7", "EP7", "Episode #4", "Episode 6.5", " ").forEach {
            assertFalse(it, ExternalCatalogs.isEpisodeTitle(it))
        }
        listOf("The Journey's End", "Episode of East Blue", "12 Days").forEach {
            assertTrue(it, ExternalCatalogs.isEpisodeTitle(it))
        }
    }

    @Test
    fun theChoiceIsKeptAndTheOldPageGetsTheSameNames() {
        // A page saved before the choice existed.
        val old = DetailsLook.decode("""{"episodes":"CARDS"}""", coverAccent = null)
        assertEquals(EpisodeNames.RUSSIAN, old.episodeNames)
        // «Одинаково» of the first test build is Russian now.
        assertEquals(EpisodeNames.RUSSIAN, DetailsLook.decode("""{"episodeNames":"SAME"}""", coverAccent = null).episodeNames)
        assertEquals(EpisodeNames.ENGLISH, DetailsLook.decode(old.copy(episodeNames = EpisodeNames.ENGLISH).encode(), coverAccent = null).episodeNames)
        val source = old.copy(episodeNames = EpisodeNames.SOURCE)
        assertEquals(EpisodeNames.SOURCE, DetailsLook.decode(source.encode(), coverAccent = null).episodeNames)
    }
}
