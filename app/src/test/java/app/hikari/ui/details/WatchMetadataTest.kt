package app.hikari.ui.details

import org.junit.Assert.assertEquals
import org.junit.Test

class WatchMetadataTest {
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
        assertEquals(listOf(4L, 5L, 3L, 1L, 2L), order(entries, meta, voice = "ANIDUB", quality = 1080))
        assertEquals(listOf(1L, 3L, 4L, 5L, 2L), order(entries, meta, voice = "AniDub"))
    }

    @Test
    fun unknownVoiceQualityDoesNotInheritTheOverallResolution() {
        val entries = listOf(1L, 2L, 3L)
        val meta = mapOf(
            1L to WatchMeta(listOf("AniLibria"), listOf(1080)),
            2L to WatchMeta(listOf("AniLibria"), listOf(720), mapOf("AniLibria" to listOf(720))),
        )
        assertEquals(listOf(2L, 1L, 3L), order(entries, meta, voice = "AniLibria", quality = 1080))
        assertEquals(entries, order(entries, emptyMap(), voice = "AniLibria", quality = 1080))
    }
}
