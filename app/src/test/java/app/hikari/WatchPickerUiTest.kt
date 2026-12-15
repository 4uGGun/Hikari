package app.hikari

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.data.AppSettings
import app.hikari.ui.details.FinderState
import app.hikari.ui.details.FoundSource
import app.hikari.ui.details.SourceOption
import app.hikari.ui.details.SourcePickerSheet
import app.hikari.ui.details.WatchMeta
import app.hikari.ui.details.WatchOrderUi
import app.hikari.ui.details.WatchSearchUi
import app.hikari.ui.details.sortedWatchOptions
import app.hikari.ui.theme.HikariTheme
import eu.kanade.tachiyomi.animesource.model.SAnime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w360dp-h800dp-xhdpi")
class WatchPickerUiTest {
    @get:Rule val compose = createComposeRule()

    private val options = listOf(
        SourceOption(10, 1, "Первый", "ru", loading = false),
        SourceOption(20, 2, "Второй", "ru", loading = false),
    )
    private val auto = FinderState(started = true, sources = options.map {
        FoundSource(it.sourceId, it.name, it.lang, loading = false)
    })
    private var search by mutableStateOf(WatchSearchUi("Фрирен"))
    private var manual by mutableStateOf(FinderState())
    private var order by mutableStateOf(
        WatchOrderUi(
            voices = listOf("AniDUB", "AniLibria"),
            metadata = mapOf(
                10L to WatchMeta(listOf("AniLibria"), listOf(720), mapOf("AniLibria" to listOf(720))),
                20L to WatchMeta(listOf("AniDUB"), listOf(1080), mapOf("AniDUB" to listOf(1080))),
            ),
        ),
    )
    private var picked: Long? = null

    private fun open() {
        compose.setContent {
            HikariTheme(AppSettings()) {
                SourcePickerSheet(
                    title = "Фрирен", auto = auto, manual = manual,
                    options = sortedWatchOptions(options, order.metadata, order.voice, order.quality),
                    selected = 10, showAll = false, onSelect = { picked = it.entryId }, onShowAll = {},
                    onPick = { source, _ -> picked = source.sourceId },
                    onRetry = {}, onOpenSources = {}, onDismiss = {},
                    onManualSearch = { query ->
                        val match = SAnime.create().apply { title = "Ручной результат"; url = "/matched" }
                        manual = FinderState(
                            started = true, manualQuery = query,
                            sources = listOf(auto.sources.last().copy(matches = listOf(match))),
                        )
                    },
                    search = search.copy(onChange = { query, show -> search = WatchSearchUi(query, show) }),
                    order = order.copy(
                        onExpand = { order = order.copy(expanded = it) },
                        onChange = { voice, quality -> order = order.copy(voice = voice, quality = quality) },
                    ),
                )
            }
        }
        compose.waitForIdle()
    }

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun searchIsFirstAndManualPickUsesItsOwnSource() {
        open()
        val field = compose.onNode(hasSetTextAction()).assertIsDisplayed()
        assertTrue(field.fetchSemanticsNode().boundsInRoot.top < top("Сортировка"))
        field.performTextReplacement(" Frieren ")
        compose.onNodeWithText("Найти").performClick()
        compose.onNodeWithText("Ручной результат").assertIsDisplayed().performClick()
        assertEquals("Frieren", manual.manualQuery)
        assertEquals(2L, picked)
        compose.onNodeWithText("К источникам").performClick()
        compose.onNodeWithText("Ручной результат").assertDoesNotExist()
        compose.onNodeWithText("Сортировка").assertIsDisplayed()
    }

    @Test
    fun prioritiesReorderTheRowsAndResetWithoutSelectingASource() {
        open()
        compose.onNodeWithText("Сортировка").performClick()
        assertTrue(top("Первый") < top("Второй"))
        compose.onNodeWithText("Качество").performClick()
        compose.onNodeWithText("Сначала высокое").performClick()
        assertTrue(top("Второй") < top("Первый"))
        compose.onNodeWithText("Озвучка").performClick()
        compose.onNodeWithText("AniLibria").performClick()
        assertTrue(top("Первый") < top("Второй"))
        compose.onNodeWithText("Сбросить").performClick()
        compose.onNodeWithText("Сбросить").assertDoesNotExist()
        assertTrue(top("Первый") < top("Второй"))
        assertEquals(null, picked)
        compose.onNodeWithText("Второй").performClick()
        assertEquals(20L, picked)
    }
}
