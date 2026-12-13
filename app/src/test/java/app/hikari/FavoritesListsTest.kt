package app.hikari

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.catalog.ShikimoriAccount
import app.hikari.data.LibraryRepository
import app.hikari.data.ShikimoriLists
import app.hikari.data.db.CategoryEntity
import app.hikari.data.db.HikariDatabase
import app.hikari.data.db.LibraryItem
import app.hikari.ui.favorites.ALL_LISTS
import app.hikari.ui.favorites.NO_LIST
import app.hikari.ui.favorites.TAB_ALL
import app.hikari.ui.favorites.TAB_NONE
import app.hikari.ui.favorites.librarySearch
import app.hikari.ui.favorites.tabKey
import app.hikari.ui.favorites.inList
import app.hikari.ui.favorites.listNameError
import app.hikari.ui.favorites.listTabs
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Pure logic of the lists in «Библиотеке». */
class FavoritesListsTest {
    private fun item(id: Long) = LibraryItem(Samples.anime(0).copy(id = id, url = "/anime/" + id), unseen = 0, total = 12, lastWatched = 0)

    private val planned = CategoryEntity(id = 1, name = "Запланировано", position = 0, status = "planned")
    private val watching = CategoryEntity(id = 2, name = "Смотрю", position = 1, status = "watching")
    private val own = CategoryEntity(id = 7, name = "На вечер", position = 6)
    private val items = listOf(item(10), item(11), item(12), item(13))

    // 12 is in a list that was deleted, 13 is in no list.
    private val links = mapOf(10L to 1L, 11L to 1L, 12L to 99L)

    @Test
    fun `hidden tabs are left out of the row`() {
        val tabs = listTabs(items, listOf(planned, watching, own), links, ALL_LISTS, hidden = setOf(TAB_ALL, tabKey(own)))
        assertEquals(listOf(1L, NO_LIST), tabs.map { it.id })
        val noNone = listTabs(items, listOf(planned, own), links, ALL_LISTS, hidden = setOf(TAB_NONE))
        assertEquals(listOf(ALL_LISTS, 1L, 7L), noNone.map { it.id })
    }

    @Test
    fun `with every tab hidden «Все» stays`() {
        val tabs = listTabs(items, listOf(planned), links, ALL_LISTS, hidden = setOf(TAB_ALL, TAB_NONE, tabKey(planned)))
        assertEquals(listOf(ALL_LISTS), tabs.map { it.id })
    }

    @Test
    fun `a shikimori list is hidden by its status, an own one by its id`() {
        assertEquals("status:planned", tabKey(planned))
        assertEquals("list:7", tabKey(own))
        assertEquals(listOf(TAB_ALL, "status:planned", "list:7", TAB_NONE), listTabs(items, listOf(planned, own), links, ALL_LISTS).map { it.key })
    }

    @Test
    fun `library search ignores case, ё and punctuation and wants every word`() {
        fun titled(id: Long, title: String) = item(id).let { it.copy(anime = it.anime.copy(title = title)) }
        val lib = listOf(
            titled(1, "Re:Zero. Жизнь с нуля в альтернативном мире"),
            titled(2, "Ёсуга но Сора"),
            titled(3, "Атака титанов"),
        )
        assertEquals(listOf(1L), lib.librarySearch("re zero").map { it.anime.id })
        assertEquals(listOf(1L), lib.librarySearch("REZERO").map { it.anime.id })
        assertEquals(listOf(2L), lib.librarySearch("есуга").map { it.anime.id })
        assertEquals(listOf(3L), lib.librarySearch("титан атака").map { it.anime.id })
        assertEquals(lib, lib.librarySearch("  "))
        assertTrue(lib.librarySearch("наруто").isEmpty())
    }

    @Test
    fun `tabs show used lists, own lists and the titles without a list`() {
        val tabs = listTabs(items, listOf(planned, watching, own), links, ALL_LISTS)
        assertEquals(listOf(ALL_LISTS, 1L, 7L, NO_LIST), tabs.map { it.id })
        assertEquals(listOf(4, 2, 0, 2), tabs.map { it.count })
        assertTrue(tabs.single { it.id == 7L }.own)
    }

    @Test
    fun `the selected empty list keeps its tab`() {
        val tabs = listTabs(items, listOf(planned, watching, own), links, 2L)
        assertEquals(0, tabs.single { it.id == 2L }.count)
    }

    @Test
    fun `no tab for titles without a list when every title is in one`() {
        val tabs = listTabs(items.take(2), listOf(planned, watching), links, ALL_LISTS)
        assertFalse(tabs.any { it.id == NO_LIST })
    }

    @Test
    fun `filtering by list`() {
        val known = setOf(1L, 2L, 7L)
        assertEquals(listOf(10L, 11L), items.inList(1L, links, known).map { it.anime.id })
        assertEquals(listOf(12L, 13L), items.inList(NO_LIST, links, known).map { it.anime.id })
        assertEquals(items, items.inList(ALL_LISTS, links, known))
        assertTrue(items.inList(2L, links, known).isEmpty())
    }

    @Test
    fun `list names are unique ignoring case and spaces`() {
        assertEquals("Такой список уже есть", listNameError(" смотрю ", listOf("Смотрю")))
        assertNull(listNameError("Новый", listOf("Смотрю")))
        assertNull(listNameError("   ", listOf("Смотрю")))
        // Renaming to the same name with another case is fine.
        assertNull(listNameError("На Вечер", listOf("На вечер"), initial = "На вечер"))
    }

    @Test
    fun `the shikimori lists are the site statuses`() {
        assertEquals(
            listOf("planned", "watching", "rewatching", "completed", "on_hold", "dropped"),
            ShikimoriLists.ALL.map { it.key },
        )
        assertEquals("Смотрю", ShikimoriLists.title("watching"))
        assertNull(ShikimoriLists.title(null))
    }

    @Test
    fun `the user's list from the site is parsed with the anime`() {
        val text = """
            [
              {"id": 5, "status": "planned", "episodes": 0, "anime": {"id": 21, "name": "One Piece", "russian": "Ван-Пис",
                "image": {"original": "/system/animes/original/21.jpg", "preview": "/system/animes/preview/21.jpg"},
                "kind": "tv", "score": "8.7", "status": "ongoing", "episodes": 0, "episodes_aired": 1100, "aired_on": "1999-10-20"}},
              {"id": 6, "status": "completed", "episodes": 12, "anime": {"id": 30, "name": "X",
                "image": {"original": "/assets/globals/missing_original.jpg"}}},
              {"id": 7, "status": "dropped"},
              {"status": "watching", "anime": {"id": 40, "name": "No rate id"}}
            ]
        """.trimIndent()
        val list = ShikimoriAccount.parseAnimeList(text, host = "shikimori.rip")
        assertEquals(listOf(21L, 30L), list.map { it.animeId })
        val first = list[0]
        assertEquals(5L, first.rateId)
        assertEquals("planned", first.status)
        assertEquals("Ван-Пис", first.anime?.russian)
        assertEquals(8.7, first.anime!!.score, 0.001)
        assertEquals(1999, first.anime?.year)
        assertEquals(1100, first.anime?.episodesAired)
        assertEquals("https://" + "shikimori.rip" + "/system/animes/original/21.jpg", first.anime?.poster)
        assertEquals(12, list[1].episodes)
        assertNull(list[1].anime?.poster)
    }

    @Test
    fun `broken answers give an empty list`() {
        assertTrue(ShikimoriAccount.parseAnimeList("").isEmpty())
        assertTrue(ShikimoriAccount.parseAnimeList("{\"error\": 1}").isEmpty())
    }
}

/** The lists in the database: Shikimori ones first, one list per title. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class FavoritesListsRepositoryTest {
    private lateinit var db: HikariDatabase
    private lateinit var repo: LibraryRepository

    @Before
    fun setUp() {
        db = HikariDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repo = LibraryRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `shikimori lists go on top once, own lists stay after them`() = runTest {
        val own = repo.createCategory("  На вечер  ")
        val first = repo.ensureCategories()
        assertEquals(ShikimoriLists.ALL.map { it.key } + listOf(null), first.map { it.status })
        assertEquals("На вечер", first.last().name)
        assertEquals(own, first.last().id)
        assertEquals(first, repo.ensureCategories())
    }

    @Test
    fun `only own lists can be renamed and deleted`() = runTest {
        val lists = repo.ensureCategories()
        val watching = lists.first { it.status == "watching" }
        repo.renameCategory(watching.id, "Другое")
        repo.deleteCategory(watching.id)
        assertEquals("Смотрю", repo.categoryDao.get(watching.id)?.name)

        val own = repo.createCategory("Мои")
        repo.renameCategory(own, "Любимое")
        assertEquals("Любимое", repo.categoryDao.get(own)?.name)
        repo.deleteCategory(own)
        assertNull(repo.categoryDao.get(own))
    }

    @Test
    fun `putting into a list adds to favourites, unfavouriting clears the list`() = runTest {
        val lists = repo.ensureCategories()
        val planned = lists.first { it.status == "planned" }.id
        val watching = lists.first { it.status == "watching" }.id
        val id = repo.animeDao.insert(Samples.anime(0, favorite = false).copy(id = 0))

        repo.putInList(id, planned)
        assertTrue(repo.animeDao.get(id)!!.favorite)
        assertEquals(planned, repo.categoryDao.linkOf(id)?.categoryId)
        assertTrue(repo.categoryDao.linkOf(id)!!.dirty)

        // A change from the site is already there: nothing to send back.
        repo.putInList(id, watching, dirty = false)
        assertEquals(watching, repo.categoryDao.linkOf(id)?.categoryId)
        assertFalse(repo.categoryDao.linkOf(id)!!.dirty)

        repo.setFavorite(id, false)
        assertFalse(repo.animeDao.get(id)!!.favorite)
        assertNull(repo.categoryDao.linkOf(id))
    }

    @Test
    fun `deleting a list keeps its titles in favourites`() = runTest {
        repo.ensureCategories()
        val own = repo.createCategory("На вечер")
        val id = repo.animeDao.insert(Samples.anime(0, favorite = false).copy(id = 0))
        repo.putInList(id, own)
        repo.deleteCategory(own)
        assertTrue(repo.animeDao.get(id)!!.favorite)
        assertNull(repo.categoryDao.linkOf(id))
    }
}
