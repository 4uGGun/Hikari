package app.hikari.sora

import okhttp3.MediaType.Companion.toMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoraLogicTest {
    @Test
    fun lenientManifest() {
        val m = SoraManifest.parse(
            """
            {"sourceName":"Demo","iconUrl":"https://x/icon.png","author":{"name":"someone","icon":""},
             "version":"1.0.2","language":"Russian (DUB)","baseUrl":"https://demo.example/",
             "searchBaseUrl":"https://demo.example/search?q=%s","scriptUrl":"demo.js",
             "asyncJS":"true","streamAsyncJS":false,"type":"anime"}
            """.trimIndent(),
        )
        assertEquals("Demo", m.sourceName)
        assertEquals("1.0.2", m.version)
        assertTrue(m.asyncJS)
        assertFalse(m.novel)
        assertEquals("demo.js", m.scriptUrl)
        assertEquals("ru", SoraModule("https://demo.example/m.json", m).lang)
    }

    @Test
    fun languageCodes() {
        assertEquals("ru", soraLanguageCode("Russian (SUB)"))
        assertEquals("en", soraLanguageCode("English"))
        assertEquals("ja", soraLanguageCode("Japanese"))
        assertEquals("all", soraLanguageCode("Multi"))
        assertEquals("all", soraLanguageCode(""))
    }

    @Test
    fun manifestLinks() {
        assertEquals(
            "https://raw.githubusercontent.com/user/repo/main/mod/demo.json",
            SoraModuleManager.normalizeUrl("https://github.com/user/repo/blob/main/mod/demo.json"),
        )
        assertEquals(
            "https://example.org/demo.json",
            SoraModuleManager.normalizeUrl("  \"https://example.org/demo.json\" "),
        )
        assertEquals(SoraModule.idFor("https://a/b.json"), SoraModule.idFor(" https://a/b.json "))
        assertTrue(SoraModule.idFor("https://a/b.json") > 0)
    }

    @Test
    fun searchAndEpisodes() {
        val search = SoraResults.search(
            SoraResults.parseElement("\"[{\\\"title\\\":\\\"A\\\",\\\"image\\\":\\\"i.jpg\\\",\\\"href\\\":\\\"/a\\\"},{\\\"title\\\":\\\"\\\",\\\"href\\\":\\\"/b\\\"}]\""),
        )
        assertEquals(listOf(SoraSearchItem("A", "i.jpg", "/a")), search)
        val episodes = SoraResults.episodes(SoraResults.parseElement("""[{"href":"/e1","number":"1"},{"href":"/e2","number":"Серия 2"},{"href":"/e3"}]"""))
        assertEquals(listOf(1.0, 2.0, 3.0), episodes.map { it.number })
    }

    @Test
    fun streamShapes() {
        assertEquals(listOf("https://v/1.m3u8"), SoraResults.streams(SoraResults.parseElement("\"https://v/1.m3u8\"")).streams.map { it.url })
        val pairs = SoraResults.streams(SoraResults.parseElement("""["SUB","https://v/s.m3u8","DUB","https://v/d.m3u8"]"""))
        assertEquals(listOf("SUB", "DUB"), pairs.streams.map { it.title })
        val objects = SoraResults.streams(
            SoraResults.parseElement(
                """{"streams":[{"title":"1080p","streamUrl":"https://v/1080.m3u8","headers":{"Referer":"https://site/"}}],"subtitles":"https://v/ru.vtt"}""",
            ),
        )
        assertEquals("https://site/", objects.streams.single().headers["Referer"])
        assertEquals(listOf("https://v/ru.vtt"), objects.subtitles)
        val single = SoraResults.streams(SoraResults.parseElement("""{"stream":"https://v/x.mp4","headers":{"Origin":"https://site"}}"""))
        assertEquals("https://site", single.streams.single().headers["Origin"])
        assertTrue(SoraResults.streams(SoraResults.parseElement("null")).streams.isEmpty())
    }

    @Test
    fun base64AndCharsets() {
        assertEquals("0J/RgNC40LLQtdGC", SoraRuntime.base64("e", "Привет"))
        assertEquals("Привет", SoraRuntime.base64("d", "0J/RgNC40LLQtdGC"))
        assertEquals("hello?", SoraRuntime.base64("d", "aGVsbG8_"))
        assertNull(SoraRuntime.base64("d", "a"))
        val cp1251 = "Привет".toByteArray(charset("windows-1251"))
        assertEquals("Привет", SoraRuntime.decode(cp1251, null, "text/html; charset=windows-1251".toMediaType()))
        val withMeta = "<html><head><meta charset=\"windows-1251\"></head>Привет".toByteArray(charset("windows-1251"))
        assertTrue(SoraRuntime.decode(withMeta, null, "text/html".toMediaType()).endsWith("Привет"))
        assertEquals("Привет", SoraRuntime.decode(cp1251, "cp1251", null))
        assertEquals("ok", SoraRuntime.decode("\uFEFFok".toByteArray(), null, null))
    }
}
