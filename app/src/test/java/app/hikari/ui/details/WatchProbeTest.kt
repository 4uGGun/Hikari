package app.hikari.ui.details

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchProbeTest {
    private fun source(vararg hosts: Hoster, fetch: suspend (Hoster) -> List<Video> = { error("Unexpected fetch") }) =
        object : AnimeSource {
            override val id = 1L
            override val name = "Test"
            override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
            override suspend fun getHosterList(episode: SEpisode) = hosts.toList()
            override suspend fun getVideoList(hoster: Hoster) = fetch(hoster)
        }

    private fun clip(title: String, vararg audio: String) = Video(
        videoUrl = "https://cdn.example/episode.mp4", videoTitle = title,
        audioTracks = audio.map { Track("https://cdn.example/audio", it) },
    )

    @Test
    fun lateCatalogueCanUseCachedLabelsWithoutSuggestingUnknownHostsAndLanguages() = runTest {
        val cached = inspectWatchMeta(
            source(Hoster(hosterName = "AniLiberty", videoList = listOf(clip("720p", "Русский", "AniDUB Online")))),
            SEpisode.create(), emptyList(),
        )
        assertTrue(cached.complete)
        assertTrue(watchVoices(emptyList(), mapOf(1L to cached)).isEmpty())
        assertTrue(cached.hasVoice("AniLibria.TV"))
        assertTrue(cached.hasVoice("AniDUB Online"))
        assertFalse(cached.hasVoice("AniDUB"))
        assertEquals(listOf(720), cached.heightsFor("АниЛибрия"))
        assertEquals(listOf("AniLibria"), watchVoices(listOf("AniLibria"), mapOf(1L to cached)))
    }

    @Test
    fun observedAudioKeepsOwnHeightsAcrossEpisodesAndExcludesSubtitleOrPlayerLabels() = runTest {
        suspend fun inspect(video: Video) = inspectWatchMeta(
            source(Hoster(hosterName = "Kodik", videoList = listOf(video))), SEpisode.create(), emptyList(),
        )
        val meta = listOf(
            inspect(clip("480p", "Kodik: AniLiberty")),
            inspect(clip("720p", "AniLibria")),
            inspect(clip("2160p", "Субтитры: AniLibria", "Kodik", "AniDUB")),
            inspect(clip("Авто", "Studio Band")),
        ).mergedWatchMeta()
        assertTrue(meta.hasVoice("Studio Band"))
        assertTrue(meta.heightsFor("Studio Band").isEmpty())
        assertFalse(meta.hasVoice("Kodik"))
        assertEquals(listOf(480, 720), meta.heightsFor("АниЛибрия"))
        assertEquals(listOf(2160), meta.heightsFor("AniDUB"))
        assertEquals(listOf("AniLibria"), meta.voices)
    }

    @Test
    fun knownStudioOnAnAudioTrackCanAppearBeforeCatalogueButAnArbitraryLanguageCannot() = runTest {
        val meta = inspectWatchMeta(
            source(Hoster(hosterName = "CDN West", videoList = listOf(
                clip("1080p", "Русский", "ru", "Russian", "Kodik: AniLiberty", "АниЛибрия (сабы)"),
            ))),
            SEpisode.create(), emptyList(),
        )
        assertEquals(listOf("AniLibria"), watchVoices(emptyList(), mapOf(1L to meta)))
        assertEquals(listOf(1080), meta.heightsFor("АниЛибрия"))
        assertEquals(listOf("AniLiberty"), watchVoices(listOf("AniLiberty"), mapOf(1L to meta)))
    }

    @Test
    fun inlineAndFastResultsAreVisibleBeforeASlowSiblingAndNotLostOnFailure() = runTest {
        val events = mutableListOf<String>()
        val source = source(
            Hoster(hosterName = "Kodik", videoList = listOf(clip("AniLiberty 720p"))),
            Hoster(hosterName = "Sibnet"), Hoster(hosterName = "Сервер 2"),
        ) { host ->
            if (host.hosterName == "Sibnet") {
                delay(1_000)
                events += "failure"
                error("unavailable")
            }
            delay(10)
            listOf(clip("AniDUB 1080p"))
        }
        val result = inspectWatchMeta(source, SEpisode.create(), emptyList()) { partial ->
            assertFalse(partial.complete)
            assertTrue(partial.hasVoice("AniLibria"))
            events += if (partial.hasVoice("AniDub")) "fast" else "inline"
        }
        assertEquals(listOf("inline", "fast", "failure"), events)
        assertFalse(result.complete)
        assertEquals(listOf(720), result.heightsFor("AniLibria"))
        assertEquals(listOf(1080), result.heightsFor("AniDub"))
    }

    @Test
    fun atMostTwoHostersRunTogetherAndAllContributeToTheFinalSnapshot() = runTest {
        var running = 0
        var peak = 0
        val source = source(*Array(6) { Hoster(hosterName = "Сервер $it") }) { host ->
            peak = maxOf(peak, ++running)
            delay(10)
            running--
            listOf(clip("Студия ${host.hosterName.last()} 720p"))
        }
        val result = inspectWatchMeta(source, SEpisode.create(), emptyList())
        assertTrue(result.complete)
        assertEquals(2, peak)
        assertEquals(6, result.voices.size)
    }

    @Test
    fun cancellationStopsPendingMirrorsWithoutLateCallbacks() = runTest {
        val started = CompletableDeferred<Unit>()
        var callbacks = 0
        val source = source(Hoster(hosterName = "Kodik")) {
            started.complete(Unit)
            awaitCancellation()
        }
        val job = async { inspectWatchMeta(source, SEpisode.create(), emptyList()) { callbacks++ } }
        started.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(0, callbacks)
    }
}
