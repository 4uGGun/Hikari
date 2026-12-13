package app.hikari.catalog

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

class SimilarTest {
    private lateinit var server: MockWebServer
    private val graphql = mutableListOf<String>()

    /** What Shikimori answers for Frieren (52991), cut short: the title itself and a music video are in it too. */
    private val similar = """[
        {"id": 33352, "name": "Violet Evergarden", "russian": "Вайолет Эвергарден", "kind": "tv", "score": "8.69"},
        {"id": 52991, "name": "Sousou no Frieren", "russian": "Провожающая в последний путь Фрирен", "kind": "tv", "score": "9.3"},
        {"id": 41025, "name": "Fumetsu no Anata e", "russian": "Для тебя, Бессмертный", "kind": "tv", "score": "8.35"},
        {"id": 99999, "name": "Some Song", "russian": "Клип", "kind": "music", "score": "7.0"},
        {"id": 35851, "name": "Sayonara no Asa ni", "russian": "Укрась прощальное утро цветами обещания", "kind": "movie", "score": "8.4"}
    ]"""

    /** GraphQL gives the titles in an order of its own. */
    private val catalog = """{"data": {"animes": [
        {"id": "35851", "name": "Sayonara no Asa ni", "russian": "Укрась прощальное утро цветами обещания", "kind": "movie", "score": 8.4, "status": "released", "episodes": 1, "episodesAired": 0, "airedOn": {"year": 2018}, "poster": {"mainUrl": "https://x/35851.jpg", "main2xUrl": "https://x/35851@2x.jpg"}},
        {"id": "99999", "name": "Some Song", "russian": "Клип", "kind": "music", "score": 7.0, "status": "released", "episodes": 1, "episodesAired": 0, "airedOn": {"year": 2020}, "poster": null},
        {"id": "33352", "name": "Violet Evergarden", "russian": "Вайолет Эвергарден", "kind": "tv", "score": 8.69, "status": "released", "episodes": 13, "episodesAired": 0, "airedOn": {"year": 2018}, "poster": {"mainUrl": "https://x/33352.jpg", "main2xUrl": "https://x/33352@2x.jpg"}},
        {"id": "41025", "name": "Fumetsu no Anata e", "russian": "Для тебя, Бессмертный", "kind": "tv", "score": 8.35, "status": "released", "episodes": 20, "episodesAired": 0, "airedOn": {"year": 2021}, "poster": {"mainUrl": "https://x/41025.jpg", "main2xUrl": "https://x/41025@2x.jpg"}}
    ]}}"""

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/animes/52991/similar" -> MockResponse.Builder().body(similar).build()
                "/api/graphql" -> {
                    synchronized(graphql) { graphql += request.body?.utf8().orEmpty() }
                    MockResponse.Builder().body(catalog).build()
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    /** The client goes to https://shikimori.rip: here it is the test server. */
    private fun shikimori(): Shikimori {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }.build()
        return Shikimori(client) { "shikimori.rip" }
    }

    @Test
    fun titlesLikeThisOne() = runBlocking {
        val titles = shikimori().similar(52991, censored = true)
        // The closest first, as Shikimori lists them; not the title itself, no music videos.
        assertEquals(listOf(33352L, 41025L, 35851L), titles.map { it.id })
        assertEquals("Вайолет Эвергарден", titles.first().title)
        assertEquals("https://x/33352.jpg", titles.first().poster)
        assertEquals(2018, titles.first().year)
        // Without hentai when 18+ is off.
        val asked = synchronized(graphql) { graphql.single() }
        assertTrue(asked, "censored: true" in asked && "33352" in asked && "52991" !in asked)
    }

    @Test
    fun batch_kinds_returns_movie_and_series_metadata() = runBlocking {
        val kinds = shikimori().kinds(listOf(35851, 33352, 123456))

        assertEquals(mapOf(35851L to "movie", 33352L to "tv"), kinds)
        val asked = synchronized(graphql) { graphql.single() }
        assertTrue(asked, "{ id kind }" in asked)
        assertTrue(asked, "35851,33352,123456" in asked)
    }
}
