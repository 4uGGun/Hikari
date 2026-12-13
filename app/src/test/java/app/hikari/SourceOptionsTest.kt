package app.hikari

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogMatcher
import app.hikari.catalog.Shikimori
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.details.DetailsState
import app.hikari.ui.details.MainAction
import app.hikari.ui.details.SourceOption
import app.hikari.ui.details.SourceSearch
import app.hikari.ui.details.mainAction
import app.hikari.ui.details.mergeEpisodes
import app.hikari.ui.details.preferredVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Где смотреть»: one list of episodes across sources and what the big button does. */
class SourceOptionsTest {
    private fun episodes(entry: Long, count: Int, seen: Set<Int> = emptySet(), watchedAt: Map<Int, Long> = emptyMap()) =
        (1..count).map { n ->
            EpisodeEntity(
                id = entry * 100 + n,
                animeId = entry,
                url = "/e/$n",
                name = "Серия $n",
                episodeNumber = n.toFloat(),
                sourceOrder = count - n,
                seen = n in seen,
                lastWatchedAt = watchedAt[n] ?: 0,
                lastPositionMs = if (watchedAt.containsKey(n)) 60_000 else 0,
                durationMs = if (watchedAt.containsKey(n)) 1_440_000 else 0,
            )
        }

    private fun option(entry: Long, eps: List<EpisodeEntity>, seasons: Boolean = false) =
        SourceOption(entry, entry, "S$entry", "ru", loading = false, seasons = seasons, episodes = eps)

    @Test
    fun mergedListIsAsLongAsTheLongestSource() {
        val a = option(1, episodes(1, 9))
        val b = option(2, episodes(2, 12))
        val c = option(3, emptyList(), seasons = true)
        val merged = mergeEpisodes(listOf(a, b, c), preferredEntryId = 1)
        assertEquals(12, merged.size)
        assertEquals((1..12).map { it.toFloat() }, merged.map { it.number })
        // The preferred source comes first wherever it has the episode; the rest only in the longer one.
        assertEquals(listOf(1L, 2L), merged[0].variants.map { it.option.entryId })
        assertEquals(1L, merged[0].episode.animeId)
        assertEquals(listOf(2L), merged[10].variants.map { it.option.entryId })
        assertEquals(2L, merged[10].episode.animeId)
    }

    @Test
    fun watchStateComesFromAnySource() {
        val a = option(1, episodes(1, 5, seen = setOf(1)))
        val b = option(2, episodes(2, 5, seen = setOf(2), watchedAt = mapOf(3 to 1_000L)))
        val merged = mergeEpisodes(listOf(a, b), preferredEntryId = 1)
        assertTrue(merged[0].episode.seen)
        assertTrue(merged[1].episode.seen)
        assertFalse(merged[3].episode.seen)
        // Progress of episode 3 was made in source 2: the row shows it, «Продолжить» plays it there.
        assertEquals(60_000L, merged[2].episode.lastPositionMs)
        assertEquals(2L, merged[2].preferredVariant(linkedId = 1)?.option?.entryId)
        // Not watched anywhere: the chosen source; with no choice and several sources — ask.
        assertEquals(1L, merged[4].preferredVariant(linkedId = 1)?.option?.entryId)
        assertNull(merged[4].preferredVariant(linkedId = null))
    }

    @Test
    fun episodesWithoutNumbersUseTheirPosition() {
        val unnumbered = episodes(1, 3).map { it.copy(episodeNumber = -1f) }
        val merged = mergeEpisodes(listOf(option(1, unnumbered), option(2, episodes(2, 4))), preferredEntryId = null)
        assertEquals(4, merged.size)
        assertEquals(2, merged[0].variants.size)
    }

    private val catalogue = AnimeEntity(id = 7, source = Shikimori.SOURCE_ID, url = "/animes/7", title = "Фрирен", initialized = true)

    @Test
    fun bigButtonFollowsTheSearch() {
        val searching = DetailsState(loaded = true, anime = catalogue, search = SourceSearch(started = true, running = true, total = 4))
        assertEquals(MainAction.Kind.PICKER, mainAction(searching).kind)
        assertEquals("Ищем серии…", mainAction(searching).text)

        val noSources = searching.copy(search = SourceSearch(started = true, running = false, hasSources = false))
        assertEquals(MainAction.Kind.SOURCES, mainAction(noSources).kind)

        val options = listOf(option(1, episodes(1, 3)), option(2, episodes(2, 3)))
        val merged = mergeEpisodes(options, null)
        val all = searching.copy(options = options, showAll = true, merged = merged, mergedTarget = merged.first())
        assertEquals(MainAction.Kind.PLAY_MERGED, mainAction(all).kind)
        assertEquals("Смотреть · Серия 1", mainAction(all).text)
    }

    @Test
    fun russianSourcesAlsoTryTheEnglishName() {
        val names = CatalogMatcher.Names.of(
            CatalogAnime(id = 1, name = "Sousou no Frieren", russian = "Провожающая в последний путь Фрирен", english = "Frieren: Beyond Journey's End"),
        )
        assertEquals(
            listOf("Провожающая в последний путь Фрирен", "Sousou no Frieren", "Frieren: Beyond Journey's End"),
            CatalogMatcher.queries("ru", names),
        )
    }
}
