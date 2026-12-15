package app.hikari.ui.player

import app.hikari.catalog.CatalogMatcher
import app.hikari.data.AppSettings
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import rx.Observable

class IncluderSearchTest {
    private val current = EpisodeEntity(id = 7, animeId = 1, url = "show/7", name = "Серия 7", episodeNumber = 7f)
    private val source = Catalogue(2, "Другой")
    private val local = Video("https://example.test/a7", "Студия А 720p", 720)
    private val remote = IncluderChoice(2, source.name, "season/2", "Видео", "Студия Б", "б", 1080,
        Video("https://example.test/b7", "Студия Б 1080p", 1080))
    private val state = PlayerState(episode = current, sourceId = 1, sourceName = "Основной",
        playback = Playback(1, current.id, local, emptyMap(), 0, 0, 0),
        hosters = listOf(HosterItem("Видео", listOf(local))), status = null)
    private val rows = listOf(IncluderSource(1, "Основной"), IncluderSource(2, "Другой", iconUrl = "icon"),
        IncluderSource(3, "Третий"))

    @Test fun onlyOtherEnabledProvidersAreQueriedAndPinsKeepTheirOrder() {
        val settings = AppSettings(languages = setOf("ru"), pinnedSources = setOf("2", "3", "5"),
            pinnedOrder = listOf("3", "2", "5"), hiddenSources = setOf("5"))
        val all = listOf(Catalogue(4, "A", "fr"), Catalogue(3, "B", "fr"), source,
            Catalogue(6, "D"), Catalogue(5, "E"), Catalogue(1, "Текущий"), source)
        assertEquals(listOf(3L, 2L, 6L), includerProviders(all, 1, settings).map { it.id })
        assertEquals(listOf(2L), includerProviders(all, 1, settings, only = setOf(1L, 2L, 5L)).map { it.id })
        assertTrue(all.all { it.calls.isEmpty() })
    }

    @Test fun oldManualAssociationsAndWrongSeasonsDoNotLeakIntoTheEpisodeCache() {
        val right = AnimeEntity(source = 2L, url = "season/2", title = "Город грёз 2 сезон")
        val stored = listOf(right, right.copy(url = "other", title = "Другая история"),
            right.copy(url = "season/3", title = "Город грёз 3 сезон"),
            right.copy(url = "page", fetchType = AnimeEntity.FETCH_SEASONS))
        val kept = knownIncluderEntries(stored, "Dream City Season 2", "Город грёз 2 сезон / Dream City")
        assertEquals(listOf(right), kept.getValue(2L))
    }

    @Test fun cacheSkipsSearchAndOnlyRequestsCurrentEpisodeOnce() = runBlocking {
        val cache = IncluderEntry("season/2", source.episodes + source.episodes)
        val choices = autoIncluderChoices(source, current, false, listOf(cache), Semaphore(2)) {
            error("Не должны повторять поиск по тайтлу")
        }
        assertEquals("season/2", choices!!.single().titleUrl)
        assertEquals(1080, choices.single().height)
        assertEquals(listOf("video:7"), source.calls)
    }

    @Test fun exactSeasonIsSelectedEvenWhenOnlyDetailsReportSeasonsAndHaveNoUrl() = runBlocking {
        val page = SAnime.create().apply { title = "Город грёз"; url = "page" }
        val choices = autoIncluderChoices(source, current, false, emptyList(), Semaphore(2)) {
            includerEntries(source, listOf(page, page), CatalogMatcher.keys(CatalogMatcher.Names.ofTitle("Город грёз 2 сезон")))
        }
        assertEquals("season/2", choices!!.single().titleUrl)
        assertEquals(listOf("seasons:page", "episodes:season/2", "video:7"), source.calls)
    }

    @Test fun missingEpisodeAndUnknownNumberDoNotSelectAReleaseByPosition() = runBlocking {
        val candidates = listOf(IncluderEntry("release", source.episodes))
        for (number in listOf(5f, -1f, 7.5f)) {
            val result = autoIncluderChoices(source, current.copy(episodeNumber = number), false,
                emptyList(), Semaphore(1)) { candidates }
            assertTrue(result!!.isEmpty())
        }
        assertTrue(source.calls.isEmpty())
    }

    @Test fun expiredCacheFallsBackToUpdatedReferenceWithoutRequestingTheDeadCopyTwice() = runBlocking {
        val stale = SEpisode.create().apply { url = "failed"; episode_number = 7f }
        val cache = IncluderEntry("season/2", listOf(stale))
        val options = autoIncluderChoices(source, current, false, listOf(cache), Semaphore(1)) {
            listOf(cache.copy(episodes = listOf(stale) + source.episodes))
        }
        assertEquals("https://example.test/7", options!!.single().video.videoUrl)
        assertEquals(listOf("video:failed", "video:7"), source.calls)
    }

    @Test fun firstResultsAppearImmediatelyAndReopeningAvoidsRunningOrCompletedRequests() {
        val started = IncluderState().begin(rows, 1, refresh = false)
        assertFalse(started.sources.first().loading)
        assertFalse(started.shouldSearch(refresh = false))
        assertFalse(started.shouldSearch(refresh = true))
        val loaded = started.complete(2, listOf(remote, remote))
        assertEquals("icon", loaded.sources[1].iconUrl)
        assertTrue(loaded.sources[2].loading)
        assertEquals(listOf(remote), loaded.options)
        assertEquals(loaded, loaded.complete(2, null))
        val finished = loaded.complete(3, null).copy(searched = true, searching = false)
        assertEquals(1, finished.failures)
        assertNotNull(finished.sources.last().error)
        assertFalse(finished.shouldSearch(refresh = false))
        assertTrue(finished.shouldSearch(refresh = true))
        assertTrue(finished.begin(rows, 1, refresh = true).options.isEmpty())
        val afterRestore = loaded.copy(searching = false).begin(rows, 1, refresh = false)
        assertEquals(listOf(remote), afterRestore.options)
        assertEquals(listOf(3L), afterRestore.sources.filter { it.loading }.map { it.id })
    }

    @Test fun audioAndPictureChangeIndependentlyAndResetOnlyTheirOwnPart() {
        val base = state.localChoices().single()
        val withDub = requireNotNull(state.includerPair(remote, audio = true))
        assertEquals(base, withDub.picture)
        val high = remote.copy(sourceId = 3, height = 2160)
        val both = requireNotNull(state.playing(withDub).includerPair(high, audio = false, best = true))
        assertEquals(remote, both.audio)
        assertEquals(high, both.picture)
        val justPicture = requireNotNull(state.playing(both).includerPair(base, audio = true))
        assertTrue(justPicture.best)
        assertEquals(high, justPicture.picture)
        assertTrue(justPicture.audio.original)
        assertNull(state.playing(justPicture).includerPair(base, audio = false))
        val justSound = requireNotNull(state.playing(both).includerPair(base, audio = false))
        assertEquals(remote, justSound.audio)
        assertTrue(justSound.picture.original)
    }

    @Test fun nextEpisodeUsesFreshLinksAndHonoursBestRatherThanPreviousHeight() {
        val base = state.localChoices().single()
        val next = remote.copy(video = remote.video.copy(videoUrl = "https://example.test/b8"))
        val best = next.copy(height = 2160, video = next.video.copy(videoUrl = "https://example.test/b8-4k"))
        val original = base.copy(video = base.video.copy(videoUrl = "https://example.test/a8"), dubKey = "другая")
        val pool = listOf(original, next, best, best.copy(titleUrl = "season/1", height = 4320))
        val stored = requireNotNull(state.includerPair(remote, audio = false, best = true)?.saved())
        assertEquals(original, pool.restore(stored.audio, audio = true))
        assertEquals(best, pool.restore(stored.picture, audio = false))
        assertEquals(next, pool.restore(remote, audio = false))
        assertNull(pool.restore(remote.copy(dubKey = "other"), audio = true))
        assertFalse(stored.toString().contains("https://example.test/"))
    }

    @Test fun subtitleServerAndUnknownQualityAreNeverPresentedAsNamedAudio() {
        assertEquals("Студия Б", remote.confirmedDub)
        assertEquals("Kodik: AniDub", remote.copy(video = remote.video.copy(videoTitle = "Kodik: AniDub 1080p")).confirmedDub)
        for (title in listOf("Субтитры 1080p", "RU SUB", "Сервер 2", "Видео", "1080p", "", "Kodik", "Кодик", "Sibnet", "Сибнет")) {
            assertNull(remote.copy(video = remote.video.copy(videoTitle = title)).confirmedDub)
        }
        assertNull(remote.copy(video = remote.video.copy(videoUrl = "magnet:?xt=urn:btih:abc")).confirmedDub)
    }

    @Test fun providerTimeoutIsOptionalButUserCancellationPropagates() = runBlocking {
        assertNull(includerAttempt { withTimeout(0L) { "too late" } })
        val failure = runCatching { includerAttempt<Unit> { throw CancellationException("cancel") } }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals("cancel", failure?.message)
    }

    private fun PlayerState.playing(pair: IncluderPair): PlayerState {
        fun stream(c: IncluderChoice) = IncluderStream(c, c.video, emptyMap(), null, null)
        val mix = IncluderMix(stream(pair.audio), stream(pair.picture), pair.remember, pair.best)
        return copy(playback = requireNotNull(playback).copy(mix = mix))
    }

    private class Catalogue(
        override val id: Long, override val name: String, override val lang: String = "ru",
    ) : AnimeCatalogueSource {
        val calls = mutableListOf<String>()
        override val supportsLatest = true
        val episodes = listOf(8, 7, 4).map { number ->
            SEpisode.create().apply { url = number.toString(); name = "Серия $number"; episode_number = number.toFloat() }
        }

        override suspend fun getAnimeDetails(anime: SAnime) = SAnime.create().apply { fetch_type = FetchType.Seasons }
        override suspend fun getSeasonList(anime: SAnime): List<SAnime> {
            calls += "seasons:" + anime.url
            return listOf(1, 2, 3).map { n -> SAnime.create().apply { title = "Город грёз $n сезон"; url = "season/$n" } }
        }

        override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
            calls += "episodes:" + anime.url
            return episodes
        }

        override suspend fun getVideoList(episode: SEpisode): List<Video> {
            calls += "video:" + episode.url
            if (episode.url == "failed") throw java.io.IOException("Недоступно")
            return listOf(Video("https://example.test/" + episode.url, "Studio 1080p", 1080))
        }

        override fun getFilterList() = AnimeFilterList()
        @Deprecated("") override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = error("unused")
        @Deprecated("") override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> = error("unused")
        @Deprecated("") override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = error("unused")
    }
}
