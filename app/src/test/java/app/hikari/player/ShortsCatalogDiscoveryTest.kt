package app.hikari.player

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogKind
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogOrder
import app.hikari.catalog.CatalogStudio
import app.hikari.catalog.LibraryPick
import app.hikari.catalog.Shikimori
import app.hikari.data.ShortsTitleMode
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ShortsCatalogDiscoveryTest {
    private val current = CatalogAnime(1, "Clock Tower", status = "ongoing", score = 8.4)
    private val hit = CatalogAnime(2, "River Road", status = "released", score = 9.0)
    private val modest = CatalogAnime(3, "East Street", status = "released", score = 6.2)
    private val upcoming = CatalogAnime(4, "West Market", status = "anons", score = 9.3)

    @Test fun modesUseDistinctCatalogQueriesAndOnlyAppropriateTitles() {
        assertEquals(CatalogListing.ONGOING, shortsCatalogFilter(ShortsTitleMode.ONGOING).listing)
        assertEquals(CatalogListing.TOP, shortsCatalogFilter(ShortsTitleMode.BEST).listing)
        assertEquals(CatalogOrder.RANDOM, shortsCatalogFilter(ShortsTitleMode.RANDOM).order)
        val catalog = listOf(current, hit, modest, upcoming)
        assertEquals(listOf(current), catalog.filter { isEligibleShortsTitle(it, ShortsTitleMode.ONGOING) })
        assertEquals(listOf(current, hit), catalog.filter { isEligibleShortsTitle(it, ShortsTitleMode.BEST) })
        assertEquals(listOf(current, hit, modest), catalog.filter { isEligibleShortsTitle(it, ShortsTitleMode.RANDOM) })
    }

    @Test fun freshCatalogDiscoversUnwatchedTitlesAndOneRealNonTorrentEpisodeEach() = runTest {
        val saved = mutableListOf<Pair<Long, String>>()
        val inputs = listOf(current, hit, modest, upcoming, current)
        val batch = discoverShortsEpisodes(
            mode = ShortsTitleMode.RANDOM, sourceIds = listOf(10), pinnedSourceIds = emptyList(),
            random = Random(7),
            list = { filter, page, limit ->
                assertEquals(CatalogOrder.RANDOM, filter.order)
                assertEquals(1, page)
                assertTrue(limit <= 20)
                inputs
            },
            search = { _, query ->
                val expected = inputs.firstOrNull { it.name.equals(query, ignoreCase = true) }
                if (expected == null) emptyList() else listOf(
                    anime("Something Unrelated", "/other"),
                    anime(expected.name, "/a/${expected.id}"),
                )
            },
            episodes = { _, matched ->
                assertTrue(matched.url.startsWith("/a/"))
                listOf(episode("magnet:?xt=urn:btih:0123456789abcdef", 1f),
                    episode("/ep/2", 2f), episode("/ep/4", 4f), episode("/ep/4", 4f))
            },
            sourceLanguage = { "en" },
            save = { catalog, source, _, ep ->
                assertTrue(ep.url in setOf("/ep/2", "/ep/4"))
                saved += catalog.id to ep.url
                ShortsCandidate(source, catalog.id + 100, ep.episode_number.toLong(), catalog.id, catalogMalId = catalog.id)
            },
        )
        assertTrue(batch.catalogAnswered)
        assertEquals(setOf(1L, 2L, 3L), batch.candidates.map { it.catalogMalId }.toSet())
        assertEquals(3, saved.size)
    }

    @Test fun noProviderWillNotReadCatalogAndRefillExcludesExistingTitles() = runTest {
        suspend fun get(ids: List<Long>) = discoverShortsEpisodes(
            mode = ShortsTitleMode.ONGOING, sourceIds = ids, pinnedSourceIds = emptyList(),
            excludedMalIds = setOf(current.id), random = Random(2),
            list = { _, _, _ -> assertTrue(ids.isNotEmpty()); listOf(current, hit) },
            search = { _, _ -> fail("Should not search already seen or out-of-mode titles"); emptyList() },
            episodes = { _, _ -> emptyList() },
            sourceLanguage = { "en" },
            save = { _, _, _, _ -> null },
        )
        assertFalse(get(emptyList()).catalogAnswered)
        val refill = get(listOf(10))
        assertTrue(refill.catalogAnswered)
        assertTrue(refill.candidates.isEmpty())
    }

    @Test fun advancedSelectionBecomesTheActualCatalogQueryWithoutOverridingTheMode() {
        val selected = CatalogFilter(
            listing = CatalogListing.ANNOUNCED, kind = CatalogKind.MOVIE,
            genres = setOf(10, 22), excludedGenres = setOf(4), demographic = 27,
            season = "fall_2022", order = CatalogOrder.NAME, statuses = setOf("anons", "latest", "ongoing"),
            minScore = 6, durationFrom = 10, durationTo = 25, episodesFrom = 1, episodesTo = 24,
            ratings = setOf("pg_13"), origins = setOf("manga"), studio = CatalogStudio(7, "J.C.Staff"),
        )
        val best = requireNotNull(shortsCatalogFilter(ShortsTitleMode.BEST, selected))
        assertEquals(CatalogListing.TOP, best.listing)
        assertEquals(CatalogOrder.NAME, best.order)
        assertEquals(setOf("latest", "ongoing"), best.statuses)
        assertEquals(setOf("movie"), best.requestKinds)
        assertEquals(7, best.minScore)
        val args = Shikimori.listArgs(best, 1, 18, censored = true, ids = setOf(5L, 7L))
        assertTrue(args.containsAll(listOf(
            "censored: true", "ids: \"5,7\"", "order: name", "status: \"ongoing,latest\"", "kind: \"movie\"",
            "genre: \"10,22,27,!4\"", "season: \"fall_2022\"", "score: 7", "duration: \"D\"",
            "rating: \"pg_13\"", "origin: \"manga\"", "studio: \"7\"",
        )))
        val ongoing = requireNotNull(shortsCatalogFilter(ShortsTitleMode.ONGOING, selected))
        assertEquals(CatalogListing.ONGOING, ongoing.listing)
        assertTrue(Shikimori.listArgs(ongoing, 1, 18, true).contains("status: \"ongoing\""))
        assertEquals(6, ongoing.minScore)
        val random = requireNotNull(shortsCatalogFilter(ShortsTitleMode.RANDOM,
            selected.copy(order = CatalogOrder.DEFAULT)))
        assertEquals(CatalogOrder.RANDOM, random.order)
        assertEquals(setOf(10, 22), random.genres)
        val savedReleased = selected.copy(statuses = setOf("released"))
        val fixedOngoing = requireNotNull(shortsCatalogFilter(ShortsTitleMode.ONGOING, savedReleased))
        assertTrue(Shikimori.listArgs(fixedOngoing, 1, 18, true).contains("status: \"ongoing\""))
        assertEquals(setOf("released"), shortsCatalogFilter(ShortsTitleMode.RANDOM, savedReleased)?.statuses)
        assertNull(shortsCatalogFilter(ShortsTitleMode.BEST, selected.copy(statuses = setOf("anons"))))
    }

    @Test fun constrainedDiscoveryEnforcesLocalLibraryDurationCountAndFullFranchiseBeforeSearching() = runTest {
        val film = hit.copy(id = 12L, name = "Harbor Film", kind = "movie", duration = 80, episodes = 1,
            related = emptyList(), franchise = "harbor")
        val related = film.copy(id = 13L, name = "Series Film", franchise = "series")
        val excluded = film.copy(id = 14L, name = "Excluded Film")
        val tooLong = film.copy(id = 15L, name = "Long Film", duration = 140)
        val unknownLength = film.copy(id = 16L, name = "Unknown Film", duration = null)
        val tooMany = film.copy(id = 17L, name = "Many Episodes", episodes = 9)
        val unmarked = film.copy(id = 18L, name = "Outside Library")
        val all = listOf(film, related, excluded, tooLong, unknownLength, tooMany, unmarked)
        val seen = mutableListOf<String>()
        val filtered = discoverShortsEpisodes(
            mode = ShortsTitleMode.RANDOM, sourceIds = listOf(10L), pinnedSourceIds = emptyList(),
            random = Random(23),
            list = { filter, page, _ ->
                assertEquals(1, page)
                assertEquals(setOf(14), filter.genres)
                assertEquals(setOf("movie"), filter.requestKinds)
                assertTrue(filter.standaloneMovie)
                all
            },
            search = { _, query ->
                seen += query
                listOf(anime(query, "/film"))
            },
            episodes = { _, _ -> listOf(episode("/film/1", 1f)) },
            sourceLanguage = { "en" },
            save = { catalog, source, _, _ -> ShortsCandidate(source, 100L, 200L, catalog.id, catalogMalId = catalog.id) },
            filter = CatalogFilter(genres = setOf(14), standaloneMovie = true, durationFrom = 60,
                durationTo = 100, episodesFrom = 1, episodesTo = 1),
            libraryPick = LibraryPick(include = all.mapTo(mutableSetOf()) { it.id } - unmarked.id,
                exclude = setOf(excluded.id)),
            confirmStandalone = { films ->
                assertEquals(listOf(film, related), films)
                setOf(film.id)
            },
        )
        assertEquals(listOf(film.name), seen)
        assertTrue(filtered.catalogAnswered)
        assertEquals(listOf(film.id), filtered.candidates.map { it.catalogMalId })
    }

    @Test fun explicitFilterStartsOnPageOneAndReadsNextPageWithoutWideningIt() = runTest {
        val f = CatalogFilter(genres = setOf(10), episodesFrom = 12, episodesTo = 12)
        val answer = hit.copy(episodes = 12)
        val pages = mutableListOf<Int>()
        val batch = discoverShortsEpisodes(
            mode = ShortsTitleMode.BEST, sourceIds = listOf(10L), pinnedSourceIds = emptyList(),
            list = { request, page, limit ->
                pages += page
                assertEquals(setOf(10), request.genres)
                assertEquals(7, request.minScore)
                if (page == 1) List(limit) { hit.copy(id = 100L + it, episodes = 24) } else listOf(answer)
            },
            search = { _, query -> listOf(anime(query, "/answer")) },
            episodes = { _, _ -> listOf(episode("/answer/1", 1f)) },
            sourceLanguage = { "en" },
            save = { catalog, source, _, _ -> ShortsCandidate(source, 100L, 200L, catalog.id) },
            filter = f,
        )
        assertEquals(listOf(1, 2), pages)
        assertEquals(listOf(answer.id), batch.candidates.map { it.titleId })
    }

    @Test fun impossibleOrUnansweredExplicitFilterCannotRecoverWithUnfilteredWatchHistory() = runTest {
        val f = CatalogFilter(genres = setOf(10), statuses = setOf("anons"))
        val empty = discoverShortsEpisodes(
            mode = ShortsTitleMode.RANDOM, sourceIds = listOf(10L), pinnedSourceIds = emptyList(),
            list = { _, _, _ -> error("An announced-only result cannot be played") },
            search = { _, _ -> error("No source query expected") },
            episodes = { _, _ -> emptyList() }, sourceLanguage = { "en" },
            save = { _, _, _, _ -> null },
            filter = f,
        )
        assertTrue(empty.catalogAnswered)
        assertTrue(empty.candidates.isEmpty())
        assertEquals("По выбранным фильтрам нет доступных видео.", explicitShortsFilterNotice(f, true))
        assertTrue(explicitShortsFilterNotice(f, false)?.startsWith("Не удалось") == true)
        assertNull(explicitShortsFilterNotice(CatalogFilter(), false))
    }

    private fun anime(title: String, url: String) = SAnime.create().apply { this.title = title; this.url = url }
    private fun episode(url: String, number: Float) = SEpisode.create().apply {
        this.url = url; name = "Episode ${number.toInt()}"; episode_number = number
    }
}
