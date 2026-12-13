package app.hikari.sora

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class SoraReposTest {
    private val index = """
        {"repo":"https://raw.githubusercontent.com/demo/sora-modules",
         "modules":[
          {"id":"allmanga","name":"AllAnime","iconUrl":"https://allmanga.example/icon.png","category":"anime",
           "manifestUrl":"https://raw.githubusercontent.com/demo/sora-modules/main/allmanga/allmanga.json"},
          {"id":"hydra","name":"HydraHD","category":"movies/shows/anime","manifestUrl":"hydra/hydra.json","discontinued":true},
          {"id":"mangadex","name":"MangaDex","category":"mangas","manifestUrl":"https://example.org/mangadex.json"},
          {"id":"broken","name":"No link","category":"anime"}
         ]}
    """.trimIndent()

    @Test
    fun readsLibraryIndex() {
        val idx = SoraRepoParser.parseIndex(index, "https://sora-modules.example/modules.json")!!
        assertEquals(3, idx.modules.size)
        val (anime, hydra, manga) = idx.modules
        assertEquals("AllAnime", anime.name)
        assertEquals("https://allmanga.example/icon.png", anime.iconUrl)
        assertTrue(anime.isVideo && !anime.discontinued)
        // Relative links are resolved against the list.
        assertEquals("https://sora-modules.example/hydra/hydra.json", hydra.manifestUrl)
        assertTrue(hydra.discontinued)
        assertFalse(manga.isVideo)
        assertEquals("фильмы, сериалы, аниме", soraCategoryText(hydra.category))
    }

    @Test
    fun otherListShapes() {
        val plain = SoraRepoParser.parseIndex("""["https://e.org/a/one.json", "sora://module?url=https://e.org/b/two-mod.json", "https://e.org/page"]""", "https://e.org/")!!
        assertEquals(listOf("https://e.org/a/one.json", "https://e.org/b/two-mod.json"), plain.modules.map { it.manifestUrl })
        assertEquals("Two mod", plain.modules[1].name)
        // A single manifest is a module, not a library.
        val manifest = """{"sourceName":"Demo","scriptUrl":"demo.js","version":"1.0","type":"anime"}"""
        assertNull(SoraRepoParser.parseIndex(manifest, "https://e.org/demo.json"))
        assertEquals("Demo", SoraRepoParser.manifestEntry(manifest, "https://e.org/demo.json")!!.name)
        // Site links in "url" are not manifests.
        assertNull(SoraRepoParser.parseIndex("""{"modules":[{"name":"Site","url":"https://site.example/"}]}""", "https://e.org/"))
    }

    @Test
    fun scansPages() {
        val stub = """
            <html><head><title>Module Library - demo modules</title>
            <meta http-equiv="refresh" content="0; url=../#/library" /></head>
            <body><a href="sora://module?url=https%3A%2F%2Fe.org%2Fm%2Fanime.json">Add</a>
            <script>fetch('data/modules.json')</script><link rel="manifest" href="/manifest.json"></body></html>
        """.trimIndent()
        val scan = SoraRepoParser.scanHtml(stub, "https://sora-modules.example/modules/?embed=true")
        assertEquals("Module Library - demo modules", scan.title)
        assertEquals(listOf("https://e.org/m/anime.json"), scan.modules.map { it.manifestUrl })
        assertEquals(listOf("https://sora-modules.example/#/library"), scan.redirects)
        assertEquals(listOf("https://sora-modules.example/modules/data/modules.json"), scan.indexRefs)
        assertTrue(scan.jsonRefs.isEmpty())
        assertEquals(
            listOf("https://sora-modules.example/modules/modules.json", "https://sora-modules.example/modules.json", "https://sora-modules.example/api/modules.json"),
            SoraRepoParser.candidates("https://sora-modules.example/modules/?embed=true"),
        )
    }

    private fun manager(pages: Map<String, String>, asked: MutableList<String> = mutableListOf()): SoraRepoManager {
        val dir: File = Files.createTempDirectory("repos").toFile()
        return SoraRepoManager(dir, CoroutineScope(Dispatchers.Unconfined)) { url, _ ->
            asked += url
            SoraPage(url, pages[url] ?: throw IOException("HTTP 404"))
        }
    }

    @Test
    fun findsTheListBehindALibraryPage() {
        // Like sora://default_page links: a redirect stub, the list lives at the site root.
        val stub = """<html><head><title>Module Library - demo modules</title><meta http-equiv="refresh" content="0; url=../#/library"></head></html>"""
        val asked = mutableListOf<String>()
        val m = manager(
            mapOf(
                "https://sora-modules.example/modules/?embed=true" to stub,
                "https://sora-modules.example/modules.json" to index,
            ),
            asked,
        )
        val repo = m.resolve(SoraRepoManager.normalize("sora://default_page?url=https%3A%2F%2Fsora-modules.example%2Fmodules%2F%3Fembed%3Dtrue"), null)
        assertEquals("https://sora-modules.example/modules/?embed=true", repo.url)
        assertEquals("https://sora-modules.example/modules.json", repo.indexUrl)
        assertEquals("Module Library - demo modules", repo.name)
        assertEquals(3, repo.modules.size)
        assertEquals(3, asked.size)

        // Refreshing goes straight to the list.
        asked.clear()
        assertEquals(3, m.resolve(repo.url, repo).modules.size)
        assertEquals(listOf("https://sora-modules.example/modules.json"), asked)
    }

    @Test
    fun pageWithModuleLinksOnly() {
        val page = """<html><title>My modules</title><a href="sora://module?url=https://e.org/a.json">A</a> <a href='sora://module?url=https://e.org/b.json'>B</a></html>"""
        val repo = manager(mapOf("https://e.org/list" to page)).resolve("https://e.org/list", null)
        assertEquals("My modules", repo.name)
        assertEquals(listOf("https://e.org/a.json", "https://e.org/b.json"), repo.modules.map { it.manifestUrl })
    }

    @Test
    fun nothingFound() {
        try {
            manager(mapOf("https://e.org/" to "<html><title>Blog</title></html>")).resolve("https://e.org/", null)
            fail()
        } catch (e: IOException) {
            assertEquals("На странице нет списка модулей Sora", e.message)
        }
        try {
            manager(emptyMap()).resolve("https://e.org/x", null)
            fail()
        } catch (e: IOException) {
            assertEquals("HTTP 404", e.message)
        }
    }
}
