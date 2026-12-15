package app.hikari.catalog

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class VoiceoversTest {
    private lateinit var server: MockWebServer
    private lateinit var shikimori: Shikimori

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("shikimori.rip", request.url.host)
            assertEquals("GET", request.method)
            assertEquals(null, request.header("Authorization"))
            val local = request.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(request.newBuilder().url(local).build())
        }.build()
        shikimori = Shikimori(client) { "shikimori.io" }
    }

    @After
    fun tearDown() = server.close()

    private fun respond(json: String) {
        server.enqueue(MockResponse.Builder().body(json).build())
    }

    @Test
    fun creditsAreNotSubtitlesOrStudiosAndDoNotChangeThePreferredMirror() = runBlocking {
        // Excerpt of the public REST response for Frieren; extra malformed and duplicate names.
        respond("""{
            "id":52991, "fandubbers":["AniStar","AniLibria","Комната Диди"," Studio Band ","anistar","",null,42,{}],
            "fansubbers":["Crunchyroll"], "studios":[{"name":"Madhouse"}]
        }""")
        assertEquals(listOf("AniStar", "AniLibria", "Комната Диди", "Studio Band"), shikimori.voiceovers(52991))
        assertEquals("/api/animes/52991", server.takeRequest().url.encodedPath)
        assertEquals("shikimori.io", shikimori.activeMirror)
    }

    @Test
    fun unknownCreditsDoNotCreateDummyOptions() = runBlocking {
        assertTrue(shikimori.voiceovers(0).isEmpty())
        assertEquals(0, server.requestCount)
        respond("""{"id":"123","fansubbers":["Sanae"]}""")
        respond("""{"id":124,"fandubbers":null}""")
        respond("""{"id":125,"fandubbers":[]}""")
        for (id in 123L..125L) assertTrue(shikimori.voiceovers(id).isEmpty())
    }

    @Test
    fun aWrongTitleOrUnavailableServiceIsNotAnEmptySuccess() = runBlocking {
        respond("""{"id":123,"fandubbers":["Other"]}""")
        server.enqueue(MockResponse.Builder().code(503).build())
        repeat(2) {
            assertTrue(runCatching { shikimori.voiceovers(52991) }.exceptionOrNull() is IOException)
        }
        assertEquals(2, server.requestCount)
    }
}
