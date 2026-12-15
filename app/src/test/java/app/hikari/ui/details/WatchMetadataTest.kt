package app.hikari.ui.details

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchMetadataTest {
    private fun singleHoster(vararg videos: Video) = object : AnimeSource {
        override val id = 42L
        override val name = "Test"
        override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
        override suspend fun getHosterList(episode: SEpisode) =
            listOf(Hoster(hosterName = "AniLibria", videoList = videos.toList()))
    }

    @Test
    fun onlyARecognizedSingleLegacyHosterCanSupplyAMissingDub() = runBlocking {
        val source = singleHoster(Video(videoUrl = "https://cdn.example/episode.m3u8", videoTitle = "720p"))
        val episode = SEpisode.create()
        val known = inspectWatchMeta(source, episode, listOf("AniLibria"))
        assertTrue(known.complete)
        assertEquals(listOf("AniLibria"), known.voices)
        assertEquals(listOf(720), known.heightsFor("AniLibria"))
        assertTrue(inspectWatchMeta(source, episode, listOf("AniDUB")).voices.isEmpty())
    }

    @Test
    fun singleHosterDoesNotOverrideExplicitlyMissingDubOrSubtitles() = runBlocking {
        val source = singleHoster(
            // Hikari package stream explicitly declared no dub, unlike a legacy video.
            Video(videoUrl = "https://cdn.example/one.m3u8", videoTitle = "720p", internalData = "hikari-sources:v1:dub:"),
            Video(videoUrl = "https://cdn.example/two.m3u8", videoTitle = "Субтитры: AniLibria 1080p"),
        )
        val meta = inspectWatchMeta(source, SEpisode.create(), listOf("AniLibria"))
        assertTrue(meta.complete)
        assertTrue(meta.voices.isEmpty())
        assertTrue(meta.heightsFor("AniLibria").isEmpty())
    }

    // Two entries can belong to the same source. Sort the entries, not the source ids.
    private fun order(
        entries: List<Long>,
        metadata: Map<Long, WatchMeta>,
        voice: String? = null,
        quality: Int? = null,
    ): List<Long> {
        val options = entries.map { SourceOption(it, 99L, "Источник $it", "ru", loading = false) }
        return sortedWatchOptions(options, metadata, voice, quality).map { it.entryId }
    }

    @Test
    fun catalogAndSourceVoicesAreMergedWithoutRepeatingQualityOrCaseVariants() {
        val catalog = listOf(" Studio Band ", "Клён", "AniLibria", "")
        val metadata = mapOf(
            1L to WatchMeta(voices = listOf("anilibria 1080p", "КЛЕН", "AniDub", "  ")),
            2L to WatchMeta(voices = listOf("Studio-Band", "ANIDUB", "AniDub Online")),
        )
        assertEquals(
            listOf("AniDub", "AniDub Online", "AniLibria", "Studio Band", "Клён"),
            watchVoices(catalog, metadata),
        )
        assertEquals(listOf("AniDub"), watchVoices(emptyList(), mapOf(1L to WatchMeta(listOf("AniDub")))))
    }

    @Test
    fun catalogNameReplacesCompositeLabelsButNotAnotherDubWithSamePrefix() {
        // Both «AniDUB» and «AniDUB Online» are credited for Frieren.
        val voices = watchVoices(
            listOf("AniDUB", "AniDUB Online"),
            mapOf(
                1L to WatchMeta(listOf("Сервер · AniDub", "Плеер: AniDub", "Новая студия")),
                2L to WatchMeta(listOf("Хост · Плеер: AniDub Online", "AniDub Extra")),
            ),
        )
        assertEquals(listOf("AniDUB", "AniDub Extra", "AniDUB Online", "Новая студия"), voices)
    }

    @Test
    fun qualityPutsMissingAndAutoLastAndKeepsEqualRanksStable() {
        val entries = listOf(5L, 3L, 2L, 4L, 1L)
        val meta = mapOf(
            1L to WatchMeta(heights = listOf(1080, 720)),
            2L to WatchMeta(heights = listOf(0, -1)),
            3L to WatchMeta(heights = listOf(720)),
            4L to WatchMeta(heights = listOf(480, 2160)),
        )
        assertEquals(entries, order(entries, meta))
        assertEquals(listOf(3L, 1L, 4L, 5L, 2L), order(entries, meta, quality = 720))
        assertEquals(listOf(4L, 1L, 3L, 5L, 2L), order(entries, meta, quality = -1))
        assertEquals(listOf(4L, 3L, 1L, 5L, 2L), order(entries, meta, quality = -2))
    }

    @Test
    fun onlyQualitiesBelongingToTheRequestedVoiceAreConsidered() {
        val entries = listOf(1L, 2L, 3L, 4L, 5L)
        val meta = mapOf(
            1L to WatchMeta(
                listOf("AniDub", "Studio Band"), listOf(1080, 480),
                mapOf("AniDub" to listOf(480), "Studio Band" to listOf(1080)),
            ),
            2L to WatchMeta(listOf("AniDub Online"), listOf(1080), mapOf("AniDub Online" to listOf(1080))),
            3L to WatchMeta(listOf("AniDub"), listOf(720), mapOf("AniDub" to listOf(720))),
            4L to WatchMeta(listOf("Сервер · AniDub"), listOf(1080), mapOf("Сервер · AniDub" to listOf(1080))),
            5L to WatchMeta(listOf("Плеер: AniDub"), listOf(1080), mapOf("Плеер: AniDub" to listOf(1080))),
        )
        // Entry 1 only offers 1080p in another dub. Entry 2 shares a prefix, not the voice.
        assertEquals(listOf(4L, 5L, 3L, 1L), order(entries, meta, voice = "ANIDUB", quality = 1080))
        assertEquals(listOf(1L, 3L, 4L, 5L), order(entries, meta, voice = "AniDub"))
    }

    @Test
    fun unknownVoiceQualityDoesNotInheritTheOverallResolution() {
        val entries = listOf(1L, 2L, 3L)
        val meta = mapOf(
            1L to WatchMeta(listOf("AniLibria"), listOf(1080)),
            2L to WatchMeta(listOf("AniLibria"), listOf(720), mapOf("AniLibria" to listOf(720))),
        )
        assertEquals(listOf(2L, 1L), order(entries, meta, voice = "AniLibria", quality = 1080))
        assertEquals(emptyList<Long>(), order(entries, emptyMap(), voice = "AniLibria", quality = 1080))
    }

    @Test
    fun onlyConfirmedMatchesAppearAsEachSourceFinishesAndResetRestoresEverything() {
        val entries = listOf(4L, 3L, 2L, 1L)
        val meta = mutableMapOf(1L to WatchMeta(listOf("AniDUB Online")), 2L to WatchMeta())
        assertEquals(emptyList<Long>(), order(entries, meta, voice = "AniDUB"))
        meta[3L] = WatchMeta(listOf("AniDUB"))
        assertEquals(listOf(3L), order(entries, meta, voice = "AniDUB"))
        meta[4L] = WatchMeta(listOf("Kodik: AniDUB"))
        assertEquals(listOf(4L, 3L), order(entries, meta, voice = "AniDUB"))
        assertEquals(listOf(1L), order(entries, meta, voice = "AniDUB Online"))
        assertEquals(entries, order(entries, meta))
        assertEquals(entries, order(entries, meta, voice = "   "))
    }

    @Test
    fun explicitSubtitlesNeverCountAsTheDubOrContributeTheirResolution() {
        // Shikimori can credit a team for both subtitles and dubbing on the same title.
        val entries = listOf(1L, 2L, 3L)
        val meta = mapOf(
            1L to WatchMeta(listOf("Субтитры: AniDUB")),
            2L to WatchMeta(listOf("AniDUB · Subs")),
            3L to WatchMeta(
                listOf("AniDUB", "Субтитры: AniDUB", "AniDUB · Subs"), listOf(2160, 1080, 720),
                mapOf("AniDUB" to listOf(720), "Субтитры: AniDUB" to listOf(1080), "AniDUB · Subs" to listOf(2160)),
            ),
        )
        assertEquals(listOf(3L), order(entries, meta, voice = "AniDUB"))
        assertEquals(listOf(720), meta.getValue(3L).heightsFor("AniDUB"))
    }

    @Test
    fun shikimoriAliasAndPlayerLabelsMatchWithoutCollapsingDistinctTeams() {
        // VideoChoices.dubTitle turns the source labels into these two spellings.
        val entries = listOf(1L, 2L, 3L, 4L, 5L)
        val meta = mapOf(
            1L to WatchMeta(listOf("Kodik: AniLibria.TV"), listOf(720), mapOf("Kodik: AniLibria.TV" to listOf(720))),
            2L to WatchMeta(listOf("AniLibria Kodik"), listOf(1080), mapOf("AniLibria Kodik" to listOf(1080))),
            3L to WatchMeta(listOf("AniLibria Plus")),
            4L to WatchMeta(listOf("FreeDub")),
            5L to WatchMeta(listOf("Freedub Studio")),
        )
        assertEquals(listOf(2L, 1L), order(entries, meta, voice = "AniLibria", quality = 1080))
        assertEquals(listOf(720), meta.getValue(1L).heightsFor("AniLibria"))
        assertEquals(listOf(1080), meta.getValue(2L).heightsFor("AniLibria"))
        assertEquals(listOf(4L), order(entries, meta, voice = "FreeDub"))
        assertEquals(listOf(5L), order(entries, meta, voice = "FreeDub Studio"))
        assertEquals(
            listOf("AniLibria", "AniLibria Plus", "FreeDub", "Freedub Studio"),
            watchVoices(listOf("AniLibria", "FreeDub", "Freedub Studio"), meta),
        )
    }
}
