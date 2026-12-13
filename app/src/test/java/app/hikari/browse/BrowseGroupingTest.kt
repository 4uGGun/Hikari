package app.hikari.browse

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogPage
import app.hikari.data.AddonsSort
import app.hikari.data.SourcesSort
import app.hikari.extension.AvailableExtension
import app.hikari.sora.SoraModuleManager
import app.hikari.sora.SoraRepoEntry
import app.hikari.ui.browse.GroupKeys
import app.hikari.ui.browse.ModuleRepoSection
import app.hikari.ui.browse.NO_REPO
import app.hikari.ui.browse.RepoModuleItem
import app.hikari.ui.browse.SourceItem
import app.hikari.ui.browse.addonSections
import app.hikari.ui.browse.langChips
import app.hikari.ui.browse.langKey
import app.hikari.ui.browse.mergeOrder
import app.hikari.ui.browse.sourceSections
import app.hikari.ui.source.SoraDiscovery
import app.hikari.util.flagEmoji
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rx.Observable
import java.util.Collections

class BrowseGroupingTest {
    private fun src(id: Long, name: String, lang: String, repo: String = "", openedAt: Long = 0) =
        SourceItem(id, name, lang, null, supportsLatest = true, pinned = false, configurable = false, repo = repo, openedAt = openedAt)

    private val sources = listOf(
        src(1, "yuki", "ru", "Kohi", openedAt = 10),
        src(2, "Anime Go", "RU", "Kohi"),
        src(3, "Sakura", "en", "Other", openedAt = 30),
        src(4, "Hikari Demo", "all"),
        src(5, "Otaku", "ja", "Other", openedAt = 20),
        src(6, "Brasil", "pt-BR", "Other"),
    )

    @Test
    fun flags() {
        assertEquals("🇷🇺", flagEmoji("ru"))
        assertEquals("🇬🇧", flagEmoji("en"))
        assertEquals("🇯🇵", flagEmoji("ja"))
        assertEquals("🇧🇷", flagEmoji("pt-BR"))
        assertEquals("🇲🇽", flagEmoji("es-419"))
        assertEquals("🇹🇼", flagEmoji("zh-Hant"))
        assertEquals("🇺🇦", flagEmoji("uk"))
        assertEquals("🌐", flagEmoji("all"))
        assertEquals("🌐", flagEmoji("xx"))
        assertEquals("all", langKey(""))
        assertEquals("all", langKey("Other"))
        assertEquals("ru", langKey("RU"))
    }

    @Test
    fun groupsByLanguage_russianFirst_namesSorted() {
        val sections = sourceSections(sources, SourcesSort.LANGUAGE, null)
        assertEquals(listOf("ru", "all", "en", "ja", "pt-br"), sections.map { it.lang })
        assertEquals(listOf("Anime Go", "yuki"), sections[0].items.map { it.name })
        assertEquals(GroupKeys.sourceLang("ru"), sections[0].key)
    }

    @Test
    fun groupsByRepository_noRepoLast() {
        val sections = sourceSections(sources, SourcesSort.REPO, null)
        assertEquals(listOf("Kohi", "Other", NO_REPO), sections.map { it.title })
        assertEquals(listOf("Brasil", "Otaku", "Sakura"), sections[1].items.map { it.name })
    }

    @Test
    fun recentFirst_andFilterByFlag() {
        val recent = sourceSections(sources, SourcesSort.RECENT, null)
        assertEquals(listOf("Sakura", "Otaku", "yuki"), recent[0].items.map { it.name })
        assertEquals(3, recent[1].items.size)
        val russian = sourceSections(sources, SourcesSort.NAME, "ru")
        assertEquals(1, russian.size)
        assertNull(russian[0].key)
        assertEquals(listOf("Anime Go", "yuki"), russian[0].items.map { it.name })
        assertTrue(sourceSections(sources, SourcesSort.LANGUAGE, "fr").isEmpty())
    }

    @Test
    fun chipsCountLanguages() {
        val chips = langChips(listOf("ru", "RU", "en", "", "ja", "ru"))
        assertEquals(listOf("ru" to 3, "all" to 1, "en" to 1, "ja" to 1), chips.map { it.lang to it.count })
    }

    private fun ext(name: String, lang: String, repo: String) = AvailableExtension(
        name = name, pkgName = "pkg.$name", versionName = "1", versionCode = 1, libVersion = 14.0, lang = lang,
        isNsfw = false, sources = emptyList(), apkName = "$name.apk", iconUrl = "", repoUrl = "https://$repo", repoName = repo,
    )

    private val available = listOf(ext("Zeta", "ru", "Kohi"), ext("Alpha", "en", "Kohi"), ext("Beta", "ja", "Aniyomi"))
    private val repos = listOf(
        ModuleRepoSection(
            "https://sora", "Sora Modules",
            listOf(
                RepoModuleItem(SoraRepoEntry("AnimeGO", "https://m/1", language = "Russian"), false),
                RepoModuleItem(SoraRepoEntry("HiAnime", "https://m/2", language = "English"), false),
            ),
            hidden = 2,
        ),
    )

    @Test
    fun addonsByRepository() {
        val sections = addonSections(available, repos, AddonsSort.REPO, null)
        assertEquals(listOf("Aniyomi", "Kohi", "Sora Modules"), sections.map { it.title })
        assertEquals(listOf("Alpha", "Zeta"), sections[1].items.map { it.name })
        assertEquals(GroupKeys.moduleRepo("https://sora"), sections[2].key)
        assertNotNull(sections[2].moduleRepo)
        // The flag filter keeps the library (it can still be opened), but only with its Russian modules.
        val ru = addonSections(available, repos, AddonsSort.REPO, "ru")
        assertEquals(listOf("Kohi", "Sora Modules"), ru.map { it.title })
        assertEquals(listOf("AnimeGO"), ru[1].items.map { it.name })
    }

    @Test
    fun addonsByLanguage_mixExtensionsAndModules() {
        val sections = addonSections(available, repos, AddonsSort.LANGUAGE, null)
        assertEquals(listOf("ru", "en", "ja"), sections.map { it.lang })
        assertEquals(listOf("AnimeGO", "Zeta"), sections[0].items.map { it.name })
        assertEquals(listOf("Alpha", "HiAnime"), sections[1].items.map { it.name })
    }

    @Test
    fun mergeOrderMovesOnlyTheShownPart() {
        assertEquals(listOf(2L, 1L, 3L), mergeOrder(listOf(1L, 2L, 3L), listOf(2L, 1L, 3L)))
        // Only the Russian ones (1 and 3) were shown and swapped: 2 stays where it was.
        assertEquals(listOf(3L, 2L, 1L), mergeOrder(listOf(1L, 2L, 3L), listOf(3L, 1L)))
    }

    @Test
    fun moduleVersions() {
        assertTrue(SoraModuleManager.isNewerVersion("1.2.1", "1.2.0"))
        assertTrue(SoraModuleManager.isNewerVersion("v1.10", "1.9.5"))
        assertTrue(SoraModuleManager.isNewerVersion("2", "1.9"))
        assertFalse(SoraModuleManager.isNewerVersion("1.2.0", "1.2"))
        assertFalse(SoraModuleManager.isNewerVersion("1.1.9", "1.2.0"))
        assertFalse(SoraModuleManager.isNewerVersion("", "1.0"))
        assertTrue(SoraModuleManager.isNewerVersion("beta-2", "beta-1"))
    }

    /** A Sora module that can only search: knows two titles of the catalogue page, fails on one. */
    private class SearchOnly : AnimeCatalogueSource {
        override val id = 1L
        override val name = "Search only"
        override val lang = "ru"
        override val supportsLatest = false
        val queries: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
            queries += query
            if ("сломано" in query.lowercase()) error("site is down")
            val known = listOf("Магическая битва", "Фрирен, провожающая в последний путь")
            val hits = known.filter { it.lowercase().startsWith(query.lowercase().take(6)) }.map { title ->
                SAnime.create().apply { this.title = title; url = "/a/${title.length}" }
            }
            return AnimesPage(hits + SAnime.create().apply { this.title = "Совсем другое"; url = "/other" }, false)
        }
        override fun getFilterList() = AnimeFilterList()
        @Deprecated("") override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = error("no")
        @Deprecated("") override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> = error("no")
        @Deprecated("") override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = error("no")
        override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
    }

    @Test
    fun discoveryShowsOnlyWhatTheModuleHas() = runBlocking {
        val listed = mutableListOf<Pair<CatalogListing, Int>>()
        val discovery = SoraDiscovery({ listing, page ->
            listed += listing to page
            CatalogPage(
                listOf(
                    CatalogAnime(1, "Jujutsu Kaisen", russian = "Магическая битва"),
                    CatalogAnime(2, "Sousou no Frieren", russian = "Фрирен, провожающая в последний путь"),
                    CatalogAnime(3, "Nobody Has It", russian = "Никто не знает"),
                    CatalogAnime(4, "Broken", russian = "Сломано"),
                ),
                hasNext = true,
            )
        })
        val source = SearchOnly()
        val found = Collections.synchronizedList(mutableListOf<String>())
        var progress = 0 to 0
        val result = discovery.page(source, CatalogListing.POPULAR, 1, onFound = { found += it.title }, onProgress = { d, t -> progress = d to t })
        assertEquals(listOf(CatalogListing.POPULAR to 1), listed)
        assertEquals(setOf("Магическая битва", "Фрирен, провожающая в последний путь"), found.toSet())
        assertEquals(4 to 4, progress)
        assertEquals(SoraDiscovery.PageResult(hasNext = true, checked = 4, found = 2, error = null), result)
        assertTrue(source.queries.any { it == "Магическая битва" })
    }

    @Test
    fun discoveryReportsABrokenModule() = runBlocking {
        val discovery = SoraDiscovery({ _, _ -> CatalogPage(listOf(CatalogAnime(4, "Broken", russian = "Сломано")), hasNext = false) })
        val result = discovery.page(SearchOnly(), CatalogListing.ONGOING, 1, onFound = {})
        assertEquals(0, result.found)
        assertNotNull(result.error)
    }
}
