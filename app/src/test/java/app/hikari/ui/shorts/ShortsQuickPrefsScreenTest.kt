package app.hikari.ui.shorts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogOrder
import app.hikari.data.AppSettings
import app.hikari.data.ShortsCaptionStyle
import app.hikari.data.ShortsTitleMode
import app.hikari.player.ShortsEpisode
import app.hikari.ui.player.PlaybackSnapshot
import app.hikari.ui.theme.HikariTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class ShortsQuickPrefsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val feed = listOf(ShortsEpisode(1, 1, animeTitle = "Example", episodeTitle = "Episode 1"))
    private val state = mutableStateOf(ShortsTitleMode.RANDOM to CatalogFilter())
    private val loading = mutableStateOf(true)
    private val writes = mutableListOf<Pair<ShortsTitleMode, CatalogFilter>>()
    private val visibility = mutableListOf<Boolean>()

    private fun showRoute(empty: Boolean) {
        compose.setContent {
            HikariTheme(AppSettings()) {
                ShortsQuickPrefsHost(
                    onVisibilityChange = { visibility += it },
                    content = { onSettingsClick ->
                        if (empty) {
                            ShortsEmptyState(
                                loading = loading.value, unavailable = true, retry = {},
                                notice = "Нет доступных серий.", onSettingsClick = onSettingsClick,
                            )
                        } else {
                            val pager = rememberPagerState { feed.size }
                            ShortsPager(
                                pagerState = pager, feed = feed, snapshot = PlaybackSnapshot(), clipReady = true,
                                onSettingsClick = onSettingsClick, onAddToLibrary = {}, onOpenAnime = {},
                                onTogglePlayback = {}, onSeek = {},
                            ) { Box(Modifier.fillMaxSize()) }
                        }
                    },
                    sheet = { onDismiss ->
                        val (mode, filter) = state.value
                        ShortsSettingsSheet(
                            cropZoom = 1f, clipLengthSeconds = 60, ambientLight = false, onDismiss = onDismiss,
                            onCropZoomChange = {}, onClipLengthChange = {}, onAmbientLightChange = {},
                            modelState = ModelState(), captionError = null, captionStatus = null,
                            captionStyle = ShortsCaptionStyle.HIGHLIGHT, onCaptionStyleChange = {},
                            captionHeight = 8, onCaptionHeightChange = {}, onModelChange = {},
                            titleMode = mode, titleFilter = filter, adult = false, filterLists = emptyList(),
                            onFeedPrefsChange = { nextMode, nextFilter ->
                                state.value = (nextMode to nextFilter).also(writes::add)
                            },
                        )
                    },
                )
            }
        }
    }

    private fun openGear() {
        assertEquals(1, compose.onAllNodesWithContentDescription("Настройки шортсов").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Настройки шортсов").performClick()
    }

    @Test fun gearContainsModesAndSharedFiltersAndCommitsOnlyOnClose() {
        showRoute(empty = false)
        compose.onNodeWithText("Случайное").assertDoesNotExist()
        openGear()
        compose.onNodeWithText("Случайное").assertIsSelected()
        compose.onNodeWithText("Онгоинги").assertIsDisplayed()
        compose.onNodeWithText("Лучшее").performClick().assertIsSelected()
        compose.onNodeWithText("Экшен").performClick().assertIsSelected()
        compose.onNodeWithText("Больше фильтров", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Подборка и фильтры").assertIsDisplayed()
        compose.onNodeWithText("Сортировка").assertExists()
        compose.onNodeWithText("Анонс").assertDoesNotExist()
        compose.onNodeWithText("По алфавиту").performScrollTo().performClick()
        compose.onNodeWithText("OVA").performScrollTo().performClick()
        compose.onNodeWithText("Назад к настройкам Shorts").performClick()
        compose.onNodeWithText("Экшен").assertIsSelected()
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        compose.onNodeWithText("Готово").performClick()
        compose.runOnIdle {
            assertEquals(listOf(true, false), visibility)
            assertEquals(1, writes.size)
            val (mode, filter) = writes.single()
            assertEquals(ShortsTitleMode.BEST, mode)
            assertEquals(setOf(1), filter.genres)
            assertEquals(setOf("ova"), filter.kinds)
            assertEquals(CatalogOrder.NAME, filter.order)
        }
        openGear()
        compose.onNodeWithText("Лучшее").assertIsSelected()
        compose.onNodeWithText("Экшен").assertIsSelected()
    }

    @Test fun showFromSharedFiltersAppliesTheWholeDraftAndClosesGear() {
        showRoute(empty = true)
        openGear()
        compose.onNodeWithText("Онгоинги").performClick()
        compose.onNodeWithText("Экшен").performClick()
        compose.onNodeWithText("Больше фильтров", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Статус").assertDoesNotExist()
        compose.onNodeWithText("OVA").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        compose.onNodeWithText("Показать").performClick()
        compose.onNodeWithText("Подборка и фильтры").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(true, false), visibility)
            val (mode, filter) = writes.single()
            assertEquals(ShortsTitleMode.ONGOING, mode)
            assertEquals(setOf(1), filter.genres)
            assertEquals(setOf("ova"), filter.kinds)
        }
    }

    @Test fun sameGearIsReachableDuringLoadingAndAfterAnEmptyResult() {
        showRoute(empty = true)
        openGear()
        compose.onNodeWithText("Онгоинги").performClick().assertIsSelected()
        compose.onNodeWithText("Готово").performClick()
        compose.runOnIdle { loading.value = false }
        compose.onNodeWithText("Нет доступных серий.").assertIsDisplayed()
        openGear()
        compose.onNodeWithText("Онгоинги").assertIsSelected()
        compose.onNodeWithText("Случайное").performClick()
        compose.onNodeWithText("Готово").performClick()
        compose.runOnIdle {
            assertEquals(listOf(ShortsTitleMode.ONGOING, ShortsTitleMode.RANDOM), writes.map { it.first })
        }
    }
}
