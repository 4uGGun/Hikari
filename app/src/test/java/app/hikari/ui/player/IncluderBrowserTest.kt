package app.hikari.ui.player

import app.hikari.data.AppSettings
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.source.Listing
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import rx.Observable

class IncluderBrowserTest {
    private val current = EpisodeEntity(id = 7, animeId = 1, url = "show/7", name = "Серия 7", episodeNumber = 7f)
    private val src = Catalogue(1, "Текущий")
    private val list = IncluderBrowser(sources = listOf(IncluderSource(src.id, src.name, src.lang, true, true)))
    private fun IncluderBrowser.go(request: IncluderRequest) = requireNotNull(begin(request, "Сериал / Series"))

    @Test fun listKeepsCurrentAndPinnedBeforeOtherLanguagesButNeverRevealsHiddenSources() {
        val settings = AppSettings(languages = setOf("ru"), pinnedSources = setOf("2", "3", "5"),
            pinnedOrder = listOf("3", "2", "5"), hiddenSources = setOf("5"))
        val all = listOf(Catalogue(4, "A", "fr"), Catalogue(3, "B", "fr"), Catalogue(2, "C"),
            Catalogue(6, "D"), Catalogue(5, "E"), src)
        val providers = includerSources(all, src.id, settings)
        assertEquals(listOf(1L, 3L, 2L, 6L, 4L), providers.map { it.id })
        assertTrue(all.all { it.calls.isEmpty() })
        assertNull(list.begin(IncluderRequest.Select(5), "Не показывать"))
    }

    @Test fun searchKeepsUnrelatedTitlesAndStopsOnARepeatedPage() = runBlocking {
        val first = list.go(IncluderRequest.Select(1)).fetch(src, current)
        assertEquals("Сериал", first.query)
        val custom = first.go(IncluderRequest.Search("  Другое  ")).fetch(src, current)
        assertEquals(listOf("Другое 1"), custom.titles.map { it.title })
        val second = custom.go(IncluderRequest.More).fetch(src, current)
        assertEquals(listOf("Другое 1", "Другое 2"), second.titles.map { it.title })
        val last = second.go(IncluderRequest.More).fetch(src, current)
        assertFalse(last.hasNext)
        assertNull(last.begin(IncluderRequest.More, ""))
        assertNull(last.begin(IncluderRequest.Search("   "), ""))
        assertEquals(listOf("Сериал:1", "Другое:1", "Другое:2", "Другое:3"), src.calls)
    }

    @Test fun listingAndRetryRetainContextButCancelClearsIt() = runBlocking {
        val selected = list.go(IncluderRequest.Select(1))
        val popular = selected.go(IncluderRequest.Popular).fetch(src, current)
        assertEquals(Listing.POPULAR, popular.listing)
        val latest = popular.go(IncluderRequest.Latest).fetch(src, current)
        assertEquals(Listing.LATEST, latest.listing)
        assertEquals(listOf("popular", "latest"), src.calls)
        val failed = latest.go(IncluderRequest.Search("Другой")).copy(loading = false, error = "Таймаут")
        val retried = failed.go(IncluderRequest.Retry)
        assertEquals("Другой", retried.query)
        assertNull(retried.error)
        assertTrue(retried.loading)
        assertEquals(list, retried.go(IncluderRequest.Cancel))
        val searchOnly = selected.copy(sources = listOf(IncluderSource(1, "Поиск", "ru")))
        assertNull(searchOnly.begin(IncluderRequest.Latest, ""))
        assertNull(searchOnly.begin(IncluderRequest.Popular, ""))
    }

    @Test fun exactSeasonChoiceAndBackNeverReplaceThePlayingEpisode() = runBlocking {
        val titles = list.go(IncluderRequest.Select(1)).go(IncluderRequest.Search("Другой")).fetch(src, current)
        val seasons = titles.go(IncluderRequest.Title(titles.titles.single())).fetch(src, current)
        assertEquals(IncluderStep.Seasons, seasons.step)
        val episodes = seasons.go(IncluderRequest.Title(seasons.seasons.last())).fetch(src, current)
        assertEquals(listOf(7f, 4f, 8f), episodes.episodes.map { it.episode_number })
        val choices = episodes.go(IncluderRequest.Episode(episodes.episodes[1])).fetch(src, current)
        val choice = choices.choices.single()
        assertEquals("season/2", choice.titleUrl)
        assertEquals("Серия 4", choice.manualEpisode)
        assertFalse(choice.canRemember)
        assertEquals(1080, choice.height)
        assertEquals(episodes, choices.go(IncluderRequest.Back))
        assertEquals(seasons, episodes.go(IncluderRequest.Back))
        assertEquals(titles, seasons.go(IncluderRequest.Back))
        assertEquals(list, titles.go(IncluderRequest.Back))
        assertTrue(restoreManualChoices(src, choice, current).isEmpty())
    }

    @Test fun rememberedManualTitleUsesTheNewEpisodeOfTheExactSeasonOnly() = runBlocking {
        val choice = manualIncluderChoices(src, src.season2, src.episodes[1], current).single()
        assertTrue(choice.canRemember)
        val next = current.copy(episodeNumber = 8f)
        val pool = restoreManualChoices(src, choice, next)
        val restored = requireNotNull(pool.restore(choice, audio = true))
        assertEquals("https://example.test/8", restored.video.videoUrl)
        assertEquals("season/2", restored.titleUrl)
        assertEquals("Серия 8", restored.manualEpisode)
        assertNull(pool.restore(choice.copy(dubKey = "other"), audio = true))
        assertTrue(restoreManualChoices(src, choice, current.copy(episodeNumber = -1f)).isEmpty())
        assertTrue(restoreManualChoices(src, choice, current.copy(episodeNumber = 9f)).isEmpty())
        assertTrue(restoreManualChoices(src, choice.copy(titleUrl = "season/1"), next).isEmpty())
        assertEquals(listOf("video:7", "episodes:season/2", "video:8", "episodes:season/2"), src.calls)
    }

    @Test fun providerTimeoutIsOptionalButUserCancellationPropagates() = runBlocking {
        assertNull(includerAttempt { withTimeout(0L) { "too late" } })
        val cancellation = CancellationException("cancel")
        val caught = runCatching { includerAttempt<Unit> { throw cancellation } }
        // Coroutine stack-trace recovery may propagate a copy rather than the same object.
        val failure = caught.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(cancellation.message, failure?.message)
    }

    @Test fun failedReleaseCannotMaskAnotherDubOfTheSameEpisode() = runBlocking {
        val choice = manualIncluderChoices(src, src.season2, src.episodes[1], current).single()
        val alternative = object : AnimeCatalogueSource by src {
            override suspend fun getEpisodeList(anime: SAnime) = listOf(
                SEpisode.create().apply { url = "failed"; episode_number = 8f },
                src.episodes.first(),
            )
            override suspend fun getVideoList(episode: SEpisode): List<Video> {
                if (episode.url == "failed") throw java.io.IOException("Недоступно")
                return src.getVideoList(episode)
            }
        }
        val candidates = restoreManualChoices(alternative, choice, current.copy(episodeNumber = 8f))
        assertEquals("https://example.test/8", candidates.single().video.videoUrl)
    }

    private class Catalogue(
        override val id: Long, override val name: String, override val lang: String = "ru",
    ) : AnimeCatalogueSource {
        val calls = mutableListOf<String>()
        override val supportsLatest = true
        private fun titleAt(path: String, label: String) = SAnime.create().apply { title = label; url = path }
        val season2 = titleAt("season/2", "Второй сезон")
        val episodes = listOf(8, 7, 4).map { number ->
            SEpisode.create().apply { url = number.toString(); name = "Серия $number"; episode_number = number.toFloat() }
        }

        override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
            calls += "$query:$page"
            val n = page.coerceAtMost(2)
            val item = titleAt("$query/$n", "$query $n")
            return AnimesPage(listOf(item, item, SAnime.create()), true)
        }

        override suspend fun getPopularAnime(page: Int): AnimesPage {
            calls += "popular"
            return AnimesPage(listOf(titleAt("popular", "Популярное")), false)
        }

        override suspend fun getLatestUpdates(page: Int): AnimesPage {
            calls += "latest"
            return AnimesPage(listOf(titleAt("latest", "Последнее")), false)
        }

        override suspend fun getAnimeDetails(anime: SAnime) = SAnime.create().apply { fetch_type = FetchType.Seasons }
        override suspend fun getSeasonList(anime: SAnime): List<SAnime> {
            check(anime.url.isNotBlank())
            return listOf(titleAt("season/1", "Первый сезон"), season2)
        }
        override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
            calls += "episodes:" + anime.url
            return episodes
        }

        override suspend fun getVideoList(episode: SEpisode): List<Video> {
            calls += "video:" + episode.url
            return listOf(Video("https://example.test/" + episode.url, "Studio 1080p", 1080))
        }

        override fun getFilterList() = AnimeFilterList()
        @Deprecated("") override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = error("unused")
        @Deprecated("") override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> = error("unused")
        @Deprecated("") override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = error("unused")
    }
}
