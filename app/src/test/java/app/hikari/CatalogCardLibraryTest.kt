package app.hikari

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.RelatedAnime
import app.hikari.catalog.Shikimori
import app.hikari.catalog.ShikimoriAccount
import app.hikari.catalog.ShikimoriListSync
import app.hikari.data.AppSettings
import app.hikari.data.GridLook
import app.hikari.data.LibraryRepository
import app.hikari.data.PosterCaption
import app.hikari.data.RelatedCards
import app.hikari.data.db.HikariDatabase
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.details.RelatedTitle
import app.hikari.ui.details.RelatedRow
import app.hikari.ui.details.SimilarRow
import app.hikari.ui.favorites.rememberCatalogListPicker
import app.hikari.ui.home.FeedState
import app.hikari.ui.home.HomeContent
import app.hikari.ui.home.HomeState
import app.hikari.ui.search.CatalogSearch
import app.hikari.ui.search.SearchContent
import app.hikari.ui.search.SearchState
import app.hikari.ui.theme.HikariTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class CatalogCardLibraryTest {
    @get:Rule val compose = createComposeRule()

    private val first = CatalogAnime(id = 314, name = "Первый")
    private val second = CatalogAnime(id = 927, name = "Второй")
    private val titles = listOf(first, second)
    private val opened = mutableListOf<Long>()

    private lateinit var db: HikariDatabase
    private lateinit var library: LibraryRepository
    private lateinit var sync: ShikimoriListSync
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before fun setUpLibrary() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = HikariDatabase.inMemory(context)
        library = LibraryRepository(db)
        sync = ShikimoriListSync(ShikimoriAccount(context, OkHttpClient(), "", ""), library, syncScope)
    }

    @After fun closeLibrary() {
        syncScope.cancel()
        db.close()
    }

    private fun show(content: @Composable (choose: (CatalogAnime) -> Unit) -> Unit) {
        compose.setContent {
            HikariTheme(AppSettings(grid = GridLook(caption = PosterCaption.NONE))) {
                CompositionLocalProvider(
                    LocalBottomBarPadding provides 0.dp,
                    LocalSnackbar provides remember { SnackbarHostState() },
                ) { content(rememberCatalogListPicker(library, sync, synced = false)) }
            }
        }
    }

    // Each fixture renders exactly two interactive posters. Aim at the poster, not the
    // title: with an under-poster caption the text is outside PosterFrame's touch area.
    private fun checkSecondCard() {
        val posters = compose.onAllNodes(hasClickAction())
        posters.assertCountEquals(2)
        posters[1].performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(second.id), opened) }
        compose.onAllNodes(isDialog()).assertCountEquals(0)

        fun holdSecond() {
            posters[1].performTouchInput { longClick() }
            compose.runOnIdle { assertEquals("Удержание не должно открывать страницу", listOf(second.id), opened) }
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Куда добавить «${second.title}»?").assertExists()
        }
        fun row(item: CatalogAnime) = runBlocking(Dispatchers.IO) { library.animeDao.find(Shikimori.SOURCE_ID, item.url) }
        fun categoryOf(id: Long) = runBlocking(Dispatchers.IO) { library.categoryDao.linkOf(id)?.categoryId }
        val lists = runBlocking(Dispatchers.IO) { library.ensureCategories() }
        val planned = lists.single { it.status == "planned" }
        val watching = lists.single { it.status == "watching" }

        holdSecond()
        compose.onNodeWithText("Отмена").performClick()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        assertNull("Отмена не должна создавать запись тайтла", row(second))

        holdSecond()
        compose.onNodeWithText(planned.name).performClick()
        compose.waitUntil(5_000) { row(second)?.let { categoryOf(it.id) } == planned.id }
        val saved = requireNotNull(row(second))
        assertTrue(saved.favorite)

        // A title already in the library shows its current list and moves without a new row.
        holdSecond()
        compose.onNode(hasText(planned.name) and hasContentDescription("Сейчас здесь")).assertExists()
        compose.onNodeWithText(watching.name).performClick()
        compose.waitUntil(5_000) { categoryOf(saved.id) == watching.id }
        assertEquals(saved.id, row(second)?.id)
        assertNull("Соседний тайтл не должен измениться", row(first))
        compose.runOnIdle { assertEquals(listOf(second.id), opened) }
    }

    @Test fun catalogTapOpensAndHoldOffersLists() {
        show { choose ->
            HomeContent(
                state = HomeState(feed = FeedState(items = titles, hasNext = false)),
                onOpen = { opened.add(it.id) }, onOpenAnime = {}, onPlay = {},
                onListing = {}, onFilter = {}, onLoadMore = {}, onRetry = {}, onOpenSettings = {},
                sections = emptyList(),
                onChooseList = choose,
            )
        }
        checkSecondCard()
    }

    private fun checkSimilar(cards: RelatedCards) {
        show { choose ->
            SimilarRow(titles.map { RelatedTitle(RelatedAnime(it)) }, cards, onOpen = { opened.add(it.key) }, onChooseList = choose)
        }
        checkSecondCard()
    }

    @Test fun similarOwnTapOpensAndHoldOffersLists() = checkSimilar(RelatedCards.OWN)

    @Test fun similarHomeTapOpensAndHoldOffersLists() = checkSimilar(RelatedCards.HOME)

    @Test fun relatedOwnTapOpensAndHoldOffersLists() = checkRelated(RelatedCards.OWN)

    @Test fun relatedHomeTapOpensAndHoldOffersLists() = checkRelated(RelatedCards.HOME)

    private fun checkRelated(cards: RelatedCards) {
        show { choose ->
            RelatedRow(titles.map { RelatedTitle(RelatedAnime(it)) }, cards, onOpen = { opened.add(it.key) }, onChooseList = choose)
        }
        checkSecondCard()
    }

    @Test fun catalogSearchTapOpensAndHoldOffersLists() {
        show { choose ->
            SearchContent(
                state = SearchState(
                    query = "аниме",
                    submitted = "аниме",
                    catalog = CatalogSearch(query = "аниме", items = titles),
                ),
                history = emptyList(),
                onQueryChange = {},
                onSearch = {},
                onClearHistory = {},
                onToggleOnlyResults = {},
                onOpen = { _, _ -> },
                onOpenSource = { _, _ -> },
                onOpenSources = {},
                onOpenCatalog = { opened.add(it.id) },
                onChooseCatalogList = choose,
            )
        }

        val card = compose.onNodeWithContentDescription(second.title)
        card.performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(second.id), opened) }
        compose.onAllNodes(isDialog()).assertCountEquals(0)

        card.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf(second.id), opened) }
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Куда добавить «${second.title}»?").assertExists()
    }
}
