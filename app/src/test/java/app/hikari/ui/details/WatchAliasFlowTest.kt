package app.hikari.ui.details

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-provided titles must survive the entire inspection → filter → ranking path. */
class WatchAliasFlowTest {
    private val catalog = listOf("AniLibria", "AniDUB", "AniDUB Online")
    private val options = listOf(
        SourceOption(10, 1, "Kodik", "ru", loading = false),
        SourceOption(20, 2, "Другой источник", "ru", loading = false),
    )

    private suspend fun inspect(vararg titles: Pair<String, Int>): WatchMeta {
        val source = object : AnimeSource {
            override val id = 1L
            override val name = "Kodik"
            override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
            override suspend fun getVideoList(episode: SEpisode) = titles.mapIndexed { i, (title, resolution) ->
                Video("https://source.example/7/$i.mp4", title, resolution)
            }
        }
        val episode = SEpisode.create().apply { episode_number = 7f; url = "/episode/7" }
        return inspectWatchMeta(source, episode, catalog)
    }

    @Test fun kodikAliasSurvivesInspectionAndQualityUsesOnlyTheSelectedStudio() = runBlocking {
        val kodik = inspect("AniLiberty 720p" to 720, "AniDUB Online 2160p" to 2160)
        val other = inspect("AniLibria.TV 1080p" to 1080)
        val meta = mapOf(10L to kodik, 20L to other)
        for (voice in listOf("AniLibria", "AniLiberty", "АниЛибрия")) {
            assertEquals(voice, listOf(20L, 10L), sortedWatchOptions(options, meta, voice, -1).map { it.entryId })
            assertEquals(voice, listOf(10L, 20L), sortedWatchOptions(options, meta, voice, -2).map { it.entryId })
        }
        assertTrue(sortedWatchOptions(options, meta, "AniDUB", null).isEmpty())
        assertEquals(listOf(10L), sortedWatchOptions(options, meta, "AniDUB Online", null).map { it.entryId })
    }

    @Test fun decoratedStudioIsConfirmedButSubtitlesAndSimilarNamesDoNotCount() = runBlocking {
        val decorated = inspect("Kodik: AniLibria.TV 1080p" to 1080)
        val unrelated = inspect(
            "Субтитры: AniLibria 2160p" to 2160,
            "AniLibria Extra 1080p" to 1080,
            "Сабы: AniLiberty 720p" to 720,
            "Сервер 2 720p" to 720,
        )
        val meta = mapOf(10L to decorated, 20L to unrelated)
        assertEquals(listOf(10L), sortedWatchOptions(options, meta, "AniLiberty", -1).map { it.entryId })
        assertEquals(options, sortedWatchOptions(options, meta, null, null))
    }
}
