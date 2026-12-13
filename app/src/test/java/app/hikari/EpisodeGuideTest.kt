package app.hikari

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.ExternalCatalogs
import app.hikari.data.EpisodeNames
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The frames and titles of the episodes: the sites are asked at once, the answers are kept on the phone, and a page
 * opened again shows them straight away — asking the sites only when what is kept is old.
 */
class EpisodeGuideTest {
    private lateinit var server: MockWebServer
    private lateinit var base: String
    private lateinit var dir: File
    private val asked = CopyOnWriteArrayList<String>()

    /** The sites answer; false — every one of them is down. */
    @Volatile private var up = true

    /** The second AniLibria release, as after a new episode came out with its title. */
    @Volatile private var newEpisode = false

    @Before
    fun setUp() {
        dir = File.createTempFile("guide", "").apply { delete(); mkdirs() }
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        server.start()
        base = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.close()
        dir.deleteRecursively()
    }

    private fun json(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()

    private fun route(req: RecordedRequest): MockResponse {
        val url = req.url
        val path = url.encodedPath
        asked += path
        if (!up) return MockResponse.Builder().code(503).build()
        return when {
            path == "/kitsu/mappings" -> json("""{"included":[{"type":"anime","id":"777"}]}""")
            path == "/kitsu/anime/777/episodes" -> {
                val offset = url.queryParameter("page[offset]")?.toInt() ?: 0
                val data = (offset + 1..minOf(offset + 20, 25)).joinToString(",") { n ->
                    """{"attributes":{"number":$n,"thumbnail":{"original":"https://kitsu/$n.png"}}}"""
                }
                json("""{"data":[$data],"meta":{"count":25}}""")
            }
            path == "/anilibria/api/v1/app/search/releases" ->
                json("""[{"id":5,"mal":{"id":52991},"shikimori":{"id":52991}}]""")
            path == "/anilibria/api/v1/anime/releases/5" -> {
                val third = if (newEpisode) """,{"ordinal":3,"name":"«Магия для убийства»","preview":{"src":"/p/3.jpg"}}""" else ""
                json(
                    """{"episodes":[{"ordinal":1,"name":"«Конец приключений»","preview":{"src":"/p/1.jpg"}},""" +
                        """{"ordinal":2,"name":null,"preview":{"src":"/p/2.jpg"}}$third,""" +
                        """{"ordinal":26,"name":null,"preview":{"optimized":{"src":"/p/26.webp"},"src":"/p/26.jpg"}}]}""",
                )
            }
            path == "/animelib/anime" ->
                json("""{"data":[{"slug_url":"1--frieren","shikimori_href":"https://shikimori.io/animes/52991"}]}""")
            path == "/animelib/episodes" -> json("""{"data":[{"number":"2","name":"Дело-то вовсе не в магии!"}]}""")
            path == "/tmdb/search/tv" -> json("""{"results":[{"id":3,"genre_ids":[99]},{"id":9,"genre_ids":[16]}]}""")
            path == "/tmdb/tv/9" -> {
                // An earlier season first: the title starts at the 3rd episode, on the day it came out.
                val episodes = (1..30).joinToString(",") { n ->
                    val day = java.time.LocalDate.parse("2023-09-15").plusWeeks(n - 3L)
                    val still = if (n == 29) "\"/s29.jpg\"" else "null"
                    """{"episode_number":$n,"name":"Название ${n - 2}","air_date":"$day","still_path":$still}"""
                }
                json("""{"seasons":[{"season_number":1}],"season/1":{"episodes":[$episodes]}}""")
            }
            else -> MockResponse.Builder().code(404).build()
        }
    }

    /** Blank — TMDB is not asked, as in a build without its key. */
    private var tmdbKey = ""

    private fun catalogs(now: () -> Long) = ExternalCatalogs(
        OkHttpClient(),
        { emptyMap() },
        File(dir, "scores.json"),
        jikanBase = "$base/jikan",
        kitsuBase = "$base/kitsu",
        malBase = "$base/mal",
        anilibriaBase = "$base/anilibria/api/v1",
        animelibBase = "$base/animelib",
        shikimoriInfo = { CatalogAnime(id = it, name = "Sousou no Frieren", russian = "Провожающая в последний путь Фрирен", airedOn = "2023-09-15", episodes = 28, kind = "tv") },
        tmdbBase = "$base/tmdb",
        tmdbKey = tmdbKey,
        guideDir = File(dir, "guide"),
        jikanGapMs = 0,
        now = now,
    )

    @Test
    fun framesComeFromKitsuAndAnilibriaAndStayOnThePhone() = runBlocking {
        var time = 1_000_000L
        val first = catalogs { time }.frames(52991).toList()
        assertEquals(1, first.size)
        val frames = first.single()
        // Kitsu has 25 (two pages), AniLibria fills the 26th — its optimized picture, on its own site.
        assertEquals((1..26).toList(), frames.keys.sorted())
        assertEquals("https://kitsu/1.png", frames[1])
        assertEquals("$base/anilibria/p/26.webp", frames[26])
        assertTrue(File(dir, "guide/52991.json").exists())

        // The page opened again, even after a restart: at once, and the sites are not asked.
        asked.clear()
        time += 60_000
        assertEquals(listOf(frames), catalogs { time }.frames(52991).toList())
        assertTrue(asked.toString(), asked.isEmpty())
    }

    @Test
    fun russianTitlesComeAtOnceThenFreshOnesWhenOld() = runBlocking {
        var time = 1_000_000L
        val c = catalogs { time }
        val first = c.titles(52991, EpisodeNames.RUSSIAN).toList()
        assertEquals(listOf(mapOf(1 to "Конец приключений", 2 to "Дело-то вовсе не в магии!")), first)

        // Seven hours later a new episode got its title: the known titles come first, the fresh ones after them.
        newEpisode = true
        time += 7L * 60 * 60 * 1000
        val later = catalogs { time }.titles(52991, EpisodeNames.RUSSIAN).toList()
        assertEquals(2, later.size)
        assertEquals(first.single(), later[0])
        assertEquals(mapOf(1 to "Конец приключений", 2 to "Дело-то вовсе не в магии!", 3 to "Магия для убийства"), later[1])
    }

    @Test
    fun sitesDownKeepWhatIsKnownAndAskAgainNextTime() = runBlocking {
        var time = 1_000_000L
        up = false
        assertTrue(catalogs { time }.frames(52991).toList().isEmpty())
        assertTrue(catalogs { time }.titles(52991, EpisodeNames.RUSSIAN).toList().isEmpty())
        // Nothing was kept: the sites are asked again as soon as they are back.
        up = true
        assertEquals(26, catalogs { time }.episodeFrames(52991).size)

        // Old titles and the sites down: the old ones still show, and nothing is lost.
        val known = catalogs { time }.episodeTitles(52991, EpisodeNames.RUSSIAN)
        up = false
        time += 7L * 60 * 60 * 1000
        assertEquals(listOf(known), catalogs { time }.titles(52991, EpisodeNames.RUSSIAN).toList())
        up = true
        assertEquals(known, catalogs { time }.episodeTitles(52991, EpisodeNames.RUSSIAN))
    }

    @Test
    fun tmdbGivesTheTitlesWhenItHasMoreAndFillsTheFrames() = runBlocking {
        tmdbKey = "key"
        val titles = catalogs { 1_000_000L }.episodeTitles(52991, EpisodeNames.RUSSIAN)
        // TMDB has 28 titles (its 3rd episode is the 1st of the title), AnimeLib and AniLibria one each.
        assertEquals((1..28).toList(), titles.keys.sorted())
        assertEquals("Название 1", titles[1])
        assertEquals("Название 28", titles[28])
        // Kitsu and AniLibria give 26 frames; TMDB only fills the 27th.
        val frames = catalogs { 1_000_000L }.episodeFrames(52991)
        assertEquals("https://kitsu/1.png", frames[1])
        assertEquals("https://image.tmdb.org/t/p/w300/s29.jpg", frames[27])
        assertEquals(27, frames.size)
        assertTrue(asked.toString(), asked.none { it == "/tmdb/tv/3" })
    }

    @Test
    fun keptByTheOldVersionIsShownAndAskedAgain() = runBlocking {
        val old = """{"ru":{"at":999000,"map":{"1":"Старое"}}}"""
        File(dir, "guide").mkdirs()
        File(dir, "guide/52991.json").writeText(old)
        // Kept a second ago, but by the version before TMDB: shown at once, then asked again.
        val got = catalogs { 1_000_000L }.titles(52991, EpisodeNames.RUSSIAN).toList()
        assertEquals(mapOf(1 to "Старое"), got.first())
        assertEquals(mapOf(1 to "Конец приключений", 2 to "Дело-то вовсе не в магии!"), got.last())
    }

    @Test
    fun theSourceChoiceAsksNothing() = runBlocking {
        assertTrue(catalogs { 0L }.titles(52991, EpisodeNames.SOURCE).toList().isEmpty())
        assertTrue(asked.isEmpty())
    }
}
