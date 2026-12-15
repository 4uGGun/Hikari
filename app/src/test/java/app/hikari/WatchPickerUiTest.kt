package app.hikari

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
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
import app.hikari.ui.details.WatchMetaProgress
import app.hikari.ui.details.WatchOrderUi
import app.hikari.ui.details.WatchSearchUi
import app.hikari.ui.details.sortedWatchOptions
import app.hikari.ui.theme.HikariTheme
import com.github.takahirom.roborazzi.captureRoboImage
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
            progress = WatchMetaProgress(completed = 2, total = 2, incomplete = 0),
            metadata = mapOf(
                10L to WatchMeta(listOf("AniLibria"), listOf(720), mapOf("AniLibria" to listOf(720))),
                20L to WatchMeta(listOf("AniDUB"), listOf(1080), mapOf("AniDUB" to listOf(1080))),
            ),
        ),
    )
    private var picked: Long? = null
    private var retries = 0
    private val differentStudio = WatchMeta(listOf("AniDUB Online"), listOf(2160), mapOf("AniDUB Online" to listOf(2160)))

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
                        onRetry = { retries++ },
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
    fun qualityReordersButVoiceHidesOtherSourcesUntilReset() {
        open()
        compose.onNodeWithText("Сортировка").performClick()
        assertTrue(top("Первый") < top("Второй"))
        compose.onNodeWithText("Качество").performClick()
        compose.onNodeWithText("Сначала высокое").performClick()
        assertTrue(top("Второй") < top("Первый"))
        compose.onNodeWithText("Озвучка").performClick()
        compose.onNodeWithText("AniLibria").performClick()
        compose.onNodeWithText("Первый").assertIsDisplayed()
        compose.onNodeWithText("Второй").assertDoesNotExist()
        compose.onNodeWithText("Все источники вместе").assertDoesNotExist()
        compose.onNodeWithText("Сбросить").performClick()
        compose.onNodeWithText("Сбросить").assertDoesNotExist()
        assertTrue(top("Первый") < top("Второй"))
        assertEquals(null, picked)
        compose.onNodeWithText("Второй").performClick()
        assertEquals(20L, picked)
    }

    @Test
    fun onlyVerifiedMatchesAppearWhileOtherSourcesAreStillLoading() {
        val known = order.metadata
        order = order.copy(
            voice = "AniDUB", expanded = true, loading = true,
            metadata = emptyMap(), progress = WatchMetaProgress(completed = 0, total = 2, incomplete = 0),
        )
        open()
        compose.onNodeWithText("Ищем озвучку «AniDUB»…", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNodeWithText("Второй").assertDoesNotExist()
        compose.onNodeWithText("Все источники вместе").assertDoesNotExist()

        compose.runOnIdle {
            order = order.copy(
                metadata = mapOf(20L to known.getValue(20L)),
                progress = WatchMetaProgress(completed = 1, total = 2, incomplete = 0),
            )
        }
        compose.onNodeWithText("Нашли «AniDUB»: 1. Ищем дальше…", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Проверено: 1 из 2").assertIsDisplayed()
        compose.onNodeWithText("Второй").assertIsDisplayed()
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).captureRoboImage("build/screenshots/02i_confirmed_dub.png")

        compose.runOnIdle {
            order = order.copy(
                loading = false, metadata = known + (10L to differentStudio),
                progress = WatchMetaProgress(completed = 2, total = 2, incomplete = 0),
            )
        }
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNodeWithText("Второй").performClick()
        assertEquals(20L, picked)
    }

    @Test
    fun noMatchesAndFailedInspectionsAreDistinctAndRetryDoesNotPickAnything() {
        order = order.copy(
            voice = "AniDUB", expanded = true,
            metadata = order.metadata + (20L to differentStudio),
        )
        open()
        compose.onNodeWithText("Озвучка «AniDUB» не найдена в проверенных сериях", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNodeWithText("Второй").assertDoesNotExist()
        compose.onNodeWithText("Повторить проверку").assertDoesNotExist()

        compose.runOnIdle {
            order = order.copy(
                metadata = emptyMap(), progress = WatchMetaProgress(completed = 2, total = 2, incomplete = 2),
            )
        }
        compose.onNodeWithText("Не удалось проверить озвучки", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Повторить проверку").performClick()
        assertEquals(1, retries)
        assertEquals(null, picked)
        compose.onNodeWithText("Сбросить").performClick()
        compose.onNodeWithText("Первый").assertExists()
        compose.onNodeWithText("Второй").assertExists()
    }

    @Test
    fun manualResultIsNotTreatedAsConfirmedUntilTheFilterIsRemoved() {
        order = order.copy(voice = "AniDUB", quality = -1)
        open()
        compose.onNode(hasSetTextAction()).performTextReplacement("Frieren")
        compose.onNodeWithText("Найти").performClick()
        compose.onNodeWithText("Ручной результат").assertDoesNotExist()
        compose.onNodeWithText("Показать без фильтра").assertIsDisplayed().performClick()
        compose.onNodeWithText("Ручной результат").assertIsDisplayed()
        assertEquals(null, order.voice)
        assertEquals(-1, order.quality)
        assertEquals(null, picked)
    }

    @Test
    fun aliasMatchRemainsSelectableWhileASecondProviderIsRetried() {
        val confirmed = WatchMeta(listOf("AniLiberty"), listOf(1080), mapOf("AniLiberty" to listOf(1080)))
        val similar = WatchMeta(listOf("AniLibria Extra"), listOf(2160), mapOf("AniLibria Extra" to listOf(2160)))
        order = order.copy(
            voice = "AniLibria", quality = -1, expanded = true,
            metadata = mapOf(20L to confirmed),
            progress = WatchMetaProgress(completed = 2, total = 2, incomplete = 1),
        )
        open()
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNodeWithText("Повторить проверку").performClick()
        assertEquals(1, retries)
        assertEquals(null, picked)

        compose.runOnIdle {
            order = order.copy(loading = true, progress = WatchMetaProgress(completed = 1, total = 2, incomplete = 0))
        }
        compose.onNodeWithText("Второй").assertIsDisplayed()
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNodeWithText("Все источники вместе").assertDoesNotExist()

        compose.runOnIdle {
            order = order.copy(
                loading = false, metadata = order.metadata + (10L to similar),
                progress = WatchMetaProgress(completed = 2, total = 2, incomplete = 0),
            )
        }
        compose.onNodeWithText("Первый").assertDoesNotExist()
        compose.onNodeWithText("Второй").performClick()
        assertEquals(20L, picked)
    }
}
