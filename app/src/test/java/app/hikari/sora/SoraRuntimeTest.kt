package app.hikari.sora

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Runs real module scripts in the same QuickJS engine that ships in the APK (built for the desktop
 * by tools/build-quickjs-jvm.sh) against a local HTTP server.
 */
class SoraRuntimeTest {
    companion object {
        private val lib = File("build/quickjs-jvm/libquickjs-java-wrapper.so")
        private var server: MockWebServer? = null
        private lateinit var base: String

        @BeforeClass
        @JvmStatic
        fun setUp() {
            Assume.assumeTrue("QuickJS desktop build is missing — run tools/build-quickjs-jvm.sh", lib.exists())
            SoraRuntime.nativeLoader = { System.load(lib.absolutePath) }
            val s = MockWebServer()
            s.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = route(request)
            }
            s.start()
            server = s
            base = s.url("/").toString().trimEnd('/')
        }

        @AfterClass
        @JvmStatic
        fun tearDown() {
            server?.close()
        }

        private fun reply(code: Int, body: ByteArray, type: String): MockResponse =
            MockResponse.Builder()
                .code(code)
                .addHeader("Content-Type", type)
                .body(Buffer().write(body))
                .build()

        private fun route(req: RecordedRequest): MockResponse {
            val url = req.url
            val path = url.encodedPath
            return when {
                path == "/api/search" -> {
                    val q = url.queryParameter("q").orEmpty()
                    reply(200, """{"items":[{"id":1,"name":"Naruto ($q)","poster":"/p/1.jpg"},{"id":2,"name":"Boruto","poster":"/p/2.jpg"}]}""".toByteArray(), "application/json")
                }
                path.startsWith("/anime/") -> reply(200, "<html><p class=\"desc\">Ninja story</p></html>".toByteArray(), "text/html; charset=utf-8")
                path == "/api/stream" -> {
                    val body = req.body?.utf8().orEmpty()
                    if (req.method != "POST" || req.headers["X-Test"] != "1" || "\"url\"" !in body) {
                        reply(400, "bad request".toByteArray(), "text/plain")
                    } else {
                        reply(200, """{"file":"https://cdn.example/v/1.m3u8","subs":"https://cdn.example/ru.vtt"}""".toByteArray(), "application/json")
                    }
                }
                path == "/search.html" -> {
                    val html = "<div><a class=\"item\" href=\"/anime/1\"><img src=\"/p/1.jpg\"><span>Наруто</span></a>" +
                        "<a class=\"item\" href=\"/anime/2\"><img src=\"/p/2.jpg\"><span>Боруто</span></a></div>"
                    reply(200, html.toByteArray(charset("windows-1251")), "text/html; charset=windows-1251")
                }
                else -> reply(404, "not found".toByteArray(), "text/plain")
            }
        }

        private val ASYNC_MODULE = """
            const BASE = "__BASE__";
            let counter = 0;
            async function searchResults(keyword) {
              const res = await fetchv2(BASE + "/api/search?q=" + encodeURIComponent(keyword));
              const data = await res.json();
              return JSON.stringify(data.items.map(i => ({ title: i.name, image: BASE + i.poster, href: BASE + "/anime/" + i.id })));
            }
            async function extractDetails(url) {
              const html = await (await fetch(url)).text();
              const m = html.match(/<p class="desc">([^<]+)<\/p>/);
              return JSON.stringify([{ description: m ? m[1] : "N/A", aliases: "Alt name", airdate: "2024" }]);
            }
            async function extractEpisodes(url) {
              return JSON.stringify([1, 2, 3].map(n => ({ href: url + "/ep/" + n, number: n })));
            }
            async function extractStreamUrl(url) {
              await new Promise(r => setTimeout(r, 20));
              const res = await fetchv2(BASE + "/api/stream", { "X-Test": "1", "Content-Type": "application/json" }, "POST", JSON.stringify({ url: url }));
              if (!res.ok) throw new Error("HTTP " + res.status);
              const data = await res.json();
              return JSON.stringify({ streams: [{ title: "1080p", streamUrl: data.file, headers: { Referer: BASE + "/" } }], subtitles: data.subs });
            }
            function broken() { throw new Error("boom from module"); }
            function never() { return new Promise(() => {}); }
            function b64() { return btoa("hi") + "|" + atob("aGk="); }
            function bump() { counter++; return counter; }
        """.trimIndent()

        private val HTML_MODULE = """
            function searchResults(html) {
              const out = [];
              const re = /<a class="item" href="([^"]+)"><img src="([^"]+)"><span>([^<]+)<\/span><\/a>/g;
              let m;
              while ((m = re.exec(html)) !== null) out.push({ title: m[3], image: m[2], href: m[1] });
              return out;
            }
        """.trimIndent()
    }

    private val http = SoraHttp(OkHttpClient())

    private fun runtime(script: String) = SoraRuntime("Demo", { script.replace("__BASE__", base) }, http, null)

    @Test
    fun asyncModuleEndToEnd() = runBlocking {
        val manifest = SoraManifest(sourceName = "Demo", scriptUrl = "demo.js", asyncJS = true, baseUrl = base, language = "Russian")
        val source = SoraSource(SoraModule("$base/demo.json", manifest), runtime(ASYNC_MODULE), http)
        try {
            val page = source.getSearchAnime(1, "Наруто шиппуден", AnimeFilterList())
            assertEquals(listOf("Naruto (Наруто шиппуден)", "Boruto"), page.animes.map { it.title })
            assertEquals("$base/p/1.jpg", page.animes[0].thumbnail_url)

            val details = source.getAnimeDetails(page.animes[0])
            assertTrue(details.description!!.startsWith("Ninja story"))
            assertTrue("Другие названия: Alt name" in details.description!!)

            val episodes = source.getEpisodeList(page.animes[0])
            assertEquals(listOf(3f, 2f, 1f), episodes.map { it.episode_number })
            assertEquals("Серия 3", episodes[0].name)

            val video = source.getVideoList(episodes.last()).single()
            assertEquals("https://cdn.example/v/1.m3u8", video.videoUrl)
            assertEquals("$base/", video.headers!!["Referer"])
            assertEquals(1080, video.resolution)
            assertEquals(1, video.subtitleTracks.size)

            // The way the player asks for videos.
            val hosters = app.hikari.player.VideoResolver.hosters(source, episodes.last())
            assertEquals("https://cdn.example/v/1.m3u8", hosters.single().videoList!!.single().videoUrl)

            // Calls run one after another on the module thread; parallel callers all get their answers.
            val parallel = (1..4).map { async { source.getSearchAnime(1, "q$it", AnimeFilterList()).animes.size } }
            assertEquals(listOf(2, 2, 2, 2), parallel.map { it.await() })
        } finally {
            source.close()
        }
    }

    @Test
    fun htmlModuleGetsDecodedPage() = runBlocking {
        val manifest = SoraManifest(
            sourceName = "Html",
            scriptUrl = "html.js",
            asyncJS = false,
            baseUrl = base,
            searchBaseUrl = "$base/search.html?q=%s",
        )
        val source = SoraSource(SoraModule("$base/html.json", manifest), runtime(HTML_MODULE), http)
        try {
            val page = source.getSearchAnime(1, "наруто", AnimeFilterList())
            assertEquals(listOf("Наруто", "Боруто"), page.animes.map { it.title })
            assertEquals("$base/p/1.jpg", page.animes[0].thumbnail_url)
            assertEquals("/anime/1", page.animes[0].url)
        } finally {
            source.close()
        }
    }

    @Test
    fun helpersErrorsAndTimeouts() = runBlocking {
        val rt = runtime(ASYNC_MODULE)
        try {
            assertEquals("aGk=|hi", SoraResults.parseElement(rt.call("b64", emptyList(), 5_000))!!.jsonPrimitive.content)
            assertEquals("1", rt.call("bump", emptyList(), 5_000))
            assertEquals("2", rt.call("bump", emptyList(), 5_000))
            try {
                rt.call("broken", emptyList(), 5_000)
                fail("the module error must be reported")
            } catch (e: SoraScriptException) {
                assertTrue(e.message!!, "boom from module" in e.message!!)
            }
            try {
                rt.call("never", emptyList(), 500)
                fail("a call that never finishes must time out")
            } catch (e: SoraScriptException) {
                assertTrue(e.message!!, "не ответил" in e.message!!)
            }
            // The engine is still usable after an error and a timeout.
            assertEquals("3", rt.call("bump", emptyList(), 5_000))
        } finally {
            rt.close()
        }
        try {
            rt.call("bump", emptyList(), 1_000)
            fail("a closed module must not run")
        } catch (e: IllegalStateException) {
            assertTrue("выключен" in e.message!!)
        }
    }
}
