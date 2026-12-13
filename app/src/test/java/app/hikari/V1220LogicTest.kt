package app.hikari

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogRelation
import app.hikari.catalog.LibraryPick
import app.hikari.catalog.Shikimori
import app.hikari.data.HistoryTitle
import app.hikari.data.LibraryKeys
import app.hikari.data.LibraryMarks
import app.hikari.data.db.AnimeCategoryEntity
import app.hikari.data.db.AnimeRef
import app.hikari.data.db.CategoryEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.libraryMarks
import app.hikari.ui.home.filterSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Одиночный фильм» and «Моя библиотека» in the filters of «Главная». */
class V1220LogicTest {
    private fun movie(id: Long, vararg related: CatalogRelation) =
        CatalogAnime(id, "M$id", kind = "movie", episodes = 1, related = related.toList())

    @Test
    fun standaloneMovieHasNoSeriesAmongRelated() {
        // «Твоё имя»: only adverts are linked to it.
        assertEquals(true, movie(1, CatalogRelation("other", "cm")).standaloneMovie)
        // A film of a TV series: its prequel is the series.
        assertEquals(false, movie(2, CatalogRelation("prequel", "tv"), CatalogRelation("sequel", "tv")).standaloneMovie)
        // An OVA, a special and another film next to it are fine.
        assertEquals(
            true,
            movie(3, CatalogRelation("side_story", "ova"), CatalogRelation("spin_off", "special"), CatalogRelation("sequel", "movie"))
                .standaloneMovie,
        )
        // An ONA series counts as a series, an ONA of one episode does not.
        assertEquals(false, movie(4, CatalogRelation("parent_story", "ona", episodes = 12)).standaloneMovie)
        assertEquals(true, movie(5, CatalogRelation("side_story", "ona", episodes = 1)).standaloneMovie)
        // Titles that only share characters are not «Связанные».
        assertEquals(true, movie(6, CatalogRelation("character", "tv")).standaloneMovie)
        // Not a film, or nothing known of its links.
        assertEquals(false, CatalogAnime(7, "TV", kind = "tv", related = emptyList()).standaloneMovie)
        assertNull(CatalogAnime(8, "M", kind = "movie").standaloneMovie)
    }

    @Test
    fun parsesRelatedTitles() {
        val o = Json.parseToJsonElement(
            """{"id":"40456","name":"Kimetsu no Yaiba Movie","kind":"movie","related":[
                {"relationKind":"prequel","anime":{"id":"38000","kind":"tv","episodes":26}},
                {"relationKind":"adaptation","anime":null}]}""",
        ).jsonObject
        val a = Shikimori.parseAnime(o, "shikimori.rip")!!
        assertEquals(listOf(CatalogRelation("prequel", "tv", 26)), a.related)
        assertEquals(false, a.standaloneMovie)
        // Without the field (every other filter): unknown, not «no links».
        assertNull(Shikimori.parseAnime(Json.parseToJsonElement("""{"id":"1","name":"A"}""").jsonObject, "h")!!.related)
    }

    @Test
    fun standaloneMovieAsksForFilmsAndChecksLocally() {
        val f = CatalogFilter(standaloneMovie = true, kinds = setOf("tv", "ova"))
        val args = Shikimori.listArgs(f, 1, 30, true)
        assertTrue(args.contains("kind: \"movie\""))
        assertTrue(f.hasLocalChecks)
        assertTrue(f.matchesLocally(movie(1)))
        assertFalse(f.matchesLocally(movie(2, CatalogRelation("prequel", "tv"))))
        assertEquals(emptySet<String>(), f.applied().kinds)
        assertEquals(1, CatalogFilter(standaloneMovie = true).activeCount)
        assertEquals("Одиночный фильм", filterSummary(CatalogFilter(standaloneMovie = true)))
    }

    private val planned = CategoryEntity(id = 1, name = "Запланировано", status = "planned")
    private val completed = CategoryEntity(id = 2, name = "Просмотрено", status = "completed")
    private val own = CategoryEntity(id = 3, name = "На вечер")
    private val episode = EpisodeEntity(id = 1, animeId = 100, url = "/e/1", name = "1", lastWatchedAt = 5)

    private fun history(owner: Long, seen: Int, total: Int) = HistoryTitle(
        ownerId = owner, title = "", cover = null, coverSource = 0, last = episode, lastSource = 0, watchedAt = 1,
        seen = seen, total = total, sources = emptyList(), entryIds = emptyList(),
    )

    private fun shiki(localId: Long, shikimoriId: Long, favorite: Boolean = false) =
        AnimeRef(localId, Shikimori.SOURCE_ID, Shikimori.animeUrl(shikimoriId), null, favorite)

    @Test
    fun marksTitlesOfTheLibraryByShikimoriId() {
        val refs = listOf(
            shiki(10, 1001, favorite = true),
            shiki(11, 1002, favorite = true),
            shiki(12, 1003),
            shiki(13, 1004),
            // A source entry favourited in a list of its own, linked to the Shikimori entry 13.
            AnimeRef(20, 777, "/watch/x", catalogId = 13, favorite = true),
            // A source entry nobody knows on Shikimori: no id, left out.
            AnimeRef(21, 777, "/watch/y", catalogId = null, favorite = true),
        )
        val marks = libraryMarks(
            refs = refs,
            links = listOf(AnimeCategoryEntity(10, 1), AnimeCategoryEntity(11, 2), AnimeCategoryEntity(20, 3), AnimeCategoryEntity(21, 3)),
            lists = listOf(planned, completed, own),
            history = listOf(history(12, 12, 12), history(13, 3, 12)),
        )
        assertEquals(mapOf(1001L to 1L, 1002L to 2L, 1004L to 3L), marks.lists)
        assertEquals(setOf(1001L, 1002L, 1004L), marks.favorites)
        assertEquals(setOf(1003L, 1004L), marks.started)
        // Watched to the end in Hikari counts as «Просмотрено», as in «Связанные».
        assertEquals(setOf(1002L, 1003L), marks.idsOf(2))
        assertTrue(marks.has(1003, 2))
        assertFalse(marks.has(1004, 2))
        assertTrue(marks.has(1004, LibraryKeys.STARTED))
        assertTrue(marks.has(1001, LibraryKeys.FAVORITES))
    }

    @Test
    fun libraryPickShowsAndHides() {
        val marks = LibraryMarks(
            lists = mapOf(1001L to 1L, 1002L to 2L),
            favorites = setOf(1001L, 1002L),
            started = setOf(1003L),
            completed = setOf(1003L),
            completedList = 2,
        )
        val known = setOf(1L, 2L, 3L)
        // «Нет в Просмотрено»: hides what is in the list and what was watched to the end.
        val notWatched = CatalogFilter(libraryOut = setOf(2L))
        val pick = notWatched.libraryPick(marks, known)!!
        assertNull(pick.include)
        assertEquals(setOf(1002L, 1003L), pick.exclude)
        assertTrue(notWatched.matchesLocally(CatalogAnime(1001, "A"), pick))
        assertFalse(notWatched.matchesLocally(CatalogAnime(1003, "C"), pick))
        // Two lists picked: a title in any of them.
        assertEquals(setOf(1001L, 1002L, 1003L), CatalogFilter(libraryIn = setOf(1L, 2L)).libraryPick(marks, known)!!.include)
        // «В избранном», but not started.
        val p2 = CatalogFilter(libraryIn = setOf(LibraryKeys.FAVORITES), libraryOut = setOf(LibraryKeys.STARTED)).libraryPick(marks, known)!!
        assertEquals(LibraryPick(setOf(1001L, 1002L), setOf(1003L)), p2)
        // A deleted list is not a filter any more.
        assertNull(CatalogFilter(libraryIn = setOf(9L)).libraryPick(marks, known))
        assertEquals(2, CatalogFilter(libraryIn = setOf(1L), libraryOut = setOf(2L)).activeCount)
    }

    @Test
    fun libraryIdsGoToShikimori() {
        val args = Shikimori.listArgs(CatalogFilter(), 1, 30, true, ids = setOf(30L, 5L))
        assertTrue(args.contains("ids: \"5,30\""))
        assertFalse(Shikimori.listArgs(CatalogFilter(), 1, 30, true).any { it.startsWith("ids:") })
    }

    @Test
    fun summaryNamesTheLists() {
        val f = CatalogFilter(libraryIn = setOf(LibraryKeys.FAVORITES), libraryOut = setOf(2L))
        assertEquals("В избранном · кроме Просмотрено", filterSummary(f, listOf(planned, completed)))
    }

    /** A series two links away (film → special → series) still makes the film one of a series. */
    @Test
    fun franchiseComponentReachesFarSeries() {
        val f = Shikimori.FranchiseSeries(
            mapOf(1L to setOf(2L), 2L to setOf(1L, 3L), 3L to setOf(2L), 10L to setOf(11L), 11L to setOf(10L)),
            series = setOf(3L),
        )
        assertEquals(setOf(1L, 2L, 3L), f.component(1))
        assertTrue(f.component(1).any { it in f.series })
        assertFalse(f.component(10).any { it in f.series })
        assertEquals(setOf(42L), f.component(42))
    }

    /** The real catalogue: films of «Гинтамы» and «Атаки титанов» go, «Твоё имя» stays. Needs the internet: ONLINE_TESTS=1. */
    @Test
    fun standaloneMoviesOnShikimori() = kotlinx.coroutines.runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("ONLINE_TESTS") == "1")
        val shikimori = Shikimori(okhttp3.OkHttpClient()) { Shikimori.DEFAULT_MIRROR }
        val filter = CatalogFilter(listing = app.hikari.catalog.CatalogListing.POPULAR, standaloneMovie = true)
        // As the feed asks: films with their links and franchise.
        val films = listOf("Gintama", "Shingeki no Kyojin", "Kimi no Na wa").flatMap { q ->
            val ids = shikimori.search(q).items.filter { it.kind == "movie" }.map { it.id }.toSet()
            shikimori.list(filter, 1, ids = ids).items
        }
        val alone = shikimori.standaloneMovies(films)
        val names = films.associate { it.id to it.title }
        assertTrue(names.toString(), films.any { it.title.startsWith("Гинтама") })
        assertTrue(alone.map { names[it] }.toString(), alone.none { names[it]!!.startsWith("Гинтама") || names[it]!!.startsWith("Атака титанов") })
        assertTrue(32281L in alone)
    }
}
