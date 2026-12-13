package app.hikari.ui.shorts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.core.view.drawToBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.core.view.allViews
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.ShortsCaptionStyle
import kotlinx.coroutines.flow.MutableStateFlow
import app.hikari.player.ShortsEpisode
import app.hikari.ui.player.PlaybackSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class ShortsPagerTest {
    @get:Rule val compose = createComposeRule()

    private val feed = List(3) { i ->
        ShortsEpisode(
            i.toLong(), i.toLong(), animeTitle = "Аниме $i", episodeTitle = "Серия $i",
            mediaKind = if (i == 1) "Сериал" else null,
        )
    }
    private lateinit var pager: PagerState
    private val ready = mutableStateOf(true)
    private val failed = mutableStateOf(emptySet<Int>())
    private val snapshot = PlaybackSnapshot().apply { duration = 60_000 }
    private var opened: ShortsEpisode? = null
    private var toggles = 0
    private var sought = -1L

    @Test fun selectingAndCancellingCaptionModels() {
        val state = mutableStateOf(ModelState())
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                CaptionOptions(state.value, null) { model ->
                    state.value = if (model == null) ModelState(installed = state.value.installed)
                        else state.value.copy(downloading = model, percent = 45)
                }
            }
        }
        compose.onNodeWithText("Выкл.").assertIsSelected()
        compose.onNodeWithText("Tiny").performClick().assertIsSelected()
        compose.onNodeWithText("Загрузка Tiny · 45%").assertIsDisplayed()
        compose.onNodeWithText("Base").performClick().assertIsSelected()
        compose.onNodeWithText("Загрузка Base · 45%").assertIsDisplayed()
        compose.onNodeWithText("488 МБ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Small").performClick().assertIsSelected()
        compose.onNodeWithText("Загрузка Small · 45%").assertIsDisplayed()
        compose.onNodeWithText("Отменить").performClick()
        compose.runOnIdle { assertNull(state.value.downloading) }
        compose.runOnIdle { state.value = ModelState(selected = CaptionModel.SMALL, installed = setOf(CaptionModel.SMALL)) }
        compose.onNodeWithText("Скачано").assertIsDisplayed()
        compose.onNodeWithText("Small").assertIsSelected()
        compose.onNodeWithText("Выкл.").performClick().assertIsSelected()
    }

    private fun showFeed(player: ExoPlayer? = null) {
        compose.setContent {
            val indices = ShortsSessionState(episodes = feed, failed = failed.value).visibleIndices()
            pager = rememberPagerState { indices.size }
            ShortsPager(
                pager, feed, snapshot, ready.value, indices = indices,
                onSettingsClick = {}, onAddToLibrary = {}, onOpenAnime = { opened = it },
                onTogglePlayback = { toggles++ }, onSeek = { sought = it },
                boostPlayer = player,
            ) { Box(Modifier.fillMaxSize()) }
        }
    }

    private fun visibleAction(description: String) = compose.onAllNodesWithContentDescription(description).let { nodes ->
        nodes.fetchSemanticsNodes().indices.map { nodes[it] }.single { it.isDisplayed() }
    }

    private fun bounds(index: Int) = listOf(
        compose.onNodeWithText("Аниме $index"),
        compose.onNodeWithText("Серия $index"),
        compose.onNodeWithContentDescription("Настройки шортсов"),
        visibleAction("Добавить в библиотеку"),
        visibleAction("Открыть страницу аниме"),
        compose.onNodeWithContentDescription("Перемотка"),
    ).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.topLeft }

    private fun assertMoving(initial: List<Offset>) {
        val during = bounds(0)
        val distance = initial[0].y - during[0].y
        assertTrue(distance > 100f)
        for (i in listOf(0, 1, 3, 4)) assertEquals(distance, initial[i].y - during[i].y, 1f)
        for (i in listOf(2, 5)) assertEquals(initial[i], during[i])
    }

    @Test fun failureReplacesClipInPlaceAndDoesNotLeaveABrokenPageBehind() {
        showFeed()
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        compose.runOnIdle { failed.value = setOf(1) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("Аниме 2").assertIsDisplayed()
        compose.onNodeWithText("Повторить").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        visibleAction("Открыть страницу аниме").performClick()
        assertEquals(feed[2], opened)
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.onNodeWithText("Аниме 0").assertIsDisplayed()
        assertEquals(0, toggles)
    }

    @Test fun brokenPreviewsDontChangeCurrentPageOrConsumeSwipe() {
        showFeed()
        compose.runOnIdle { failed.value = setOf(1) }
        compose.onNodeWithText("Аниме 0").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        compose.onNodeWithText("Аниме 2").assertIsDisplayed()
    }

    @Test fun stylePreviewAndLiveCaptionsUseSameSelection() {
        val style = mutableStateOf(ShortsCaptionStyle.HIGHLIGHT)
        val height = mutableStateOf(8)
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>()).build()
        val cache = MutableStateFlow<Map<CaptionKey, List<List<CaptionWord>>>>(emptyMap())
        try {
            compose.setContent {
                Box(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column {
                        CaptionStylePicker(style.value, height.value, { height.value = it }) { style.value = it }
                    }
                    ShortCaption(player, CaptionModel.TINY, "a", style.value, cache, height.value)
                }
            }
            compose.onNodeWithText("Ты меня слышишь?").assertIsDisplayed()
            compose.runOnIdle { cache.value = mapOf(CaptionKey(CaptionModel.TINY, "a", 0) to
                listOf(listOf(CaptionWord("Привет", 0, 300), CaptionWord("мир", 300, 900)))) }
            compose.onNodeWithText("Привет мир").assertIsDisplayed()
            fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
            val oldTop = top("Привет мир")
            val oldPreview = top("Ты меня слышишь?")
            compose.onNodeWithContentDescription("Высота субтитров").performTouchInput {
                click(Offset(width * 0.85f, center.y))
            }
            compose.runOnIdle { assertTrue(height.value > 70) }
            assertTrue(top("Привет мир") < oldTop)
            assertTrue(top("Ты меня слышишь?") < oldPreview)
            compose.onNodeWithText("Сбросить").performClick()
            compose.runOnIdle { assertEquals(8, height.value) }
            assertEquals(oldTop, top("Привет мир"), 1f)
            compose.onNodeWithText("По слову").performClick()
            compose.onNodeWithText("ПРИВЕТ").assertIsDisplayed()
            compose.onNodeWithText("Неон").performClick()
            compose.onNodeWithText("ПРИВЕТ МИР").assertIsDisplayed()
            compose.onNodeWithText("Классика").performClick()
            compose.onNodeWithText("Привет мир").assertIsDisplayed()
        } finally {
            compose.runOnIdle { player.release() }
        }
    }

    @Test fun replayStartsFromZeroOnlyNearTheEnd() {
        assertEquals(0L, shortsResumePosition(60_000L, 60_000L))
        assertEquals(0L, shortsResumePosition(59_999L, 60_000L))
        assertEquals(0L, shortsResumePosition(58_000L, 60_000L))
        assertEquals(38_000L, shortsResumePosition(38_000L, 60_000L))
    }

    @Test fun earlyOrUnknownEndIsNotACompletedClip() {
        assertTrue(!reachedClipEnd(0L, 0L))
        assertTrue(!reachedClipEnd(0L, 60_000L))
        assertTrue(!reachedClipEnd(850L, 60_000L))
        assertTrue(reachedClipEnd(59_985L, 60_000L))
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun ambientLightFadesToBlackAtBothLimitsAndLeavesVideoClear() {
        lateinit var view: android.view.View
        val red = List(3) { Color.Red }
        val blue = List(3) { Color.Blue }
        compose.setContent {
            view = LocalView.current
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                ShortsAmbientLight(AmbientPalette(2f, red, blue, red, blue), 1f)
            }
        }
        val pixels = compose.runOnIdle { view.drawToBitmap().asImageBitmap().toPixelMap() }
        val x = pixels.width / 2
        val top = (pixels.height - x) / 2
        assertTrue(pixels[x, 1].red < 0.05f)
        assertTrue(pixels[x, top - 3].red > 0.6f)
        assertEquals(Color.Black, pixels[x, pixels.height / 2])
        assertTrue(pixels[x, pixels.height - top + 3].blue > 0.6f)
        assertTrue(pixels[x, pixels.height - 2].blue < 0.05f)
    }

    @Test fun lightFollowsTheEdgesOfEachNewFrame() {
        val sampler = AmbientSampler()
        for (y in 0 until 24) for (x in 0 until 24) {
            sampler.bitmap.setPixel(x, y, if (y < 12) android.graphics.Color.RED else android.graphics.Color.BLUE)
        }
        val first = sampler.sample(16f / 9f)
        assertTrue(first.top.all { it.red > 0.95f && it.blue < 0.05f })
        assertTrue(first.bottom.all { it.blue > 0.95f && it.red < 0.05f })
        sampler.bitmap.eraseColor(android.graphics.Color.GREEN)
        val second = sampler.sample(0.4f)
        assertTrue((second.left + second.right).all { it.green > 0.95f && it.red < 0.05f })
    }

    @Test fun titleEpisodeAndActionsMoveTogetherButTrackAndSettingsStayFixed() {
        showFeed()
        val initial = bounds(0)
        compose.onRoot().performTouchInput {
            down(Offset(centerX, height * 0.8f))
            moveTo(Offset(centerX, height * 0.6f), 60)
            moveTo(Offset(centerX, height * 0.16f), 100)
        }
        compose.runOnIdle {
            assertTrue(pager.isScrollInProgress)
            assertEquals(1, pager.currentPage)
        }
        assertMoving(initial)
        compose.onRoot().performTouchInput {
            moveTo(Offset(centerX, height * 0.8f), 120)
            up()
        }
        assertEquals(initial, bounds(0))
        assertEquals(0, toggles)
    }

    @Test fun completedClipLoopsUntilSwipedAndEarlyEndDoesNotLoop() {
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>()).build()
        try {
            player.play()
            showFeed(player)
            compose.runOnIdle {
                player.seekTo(800L)
                assertTrue(!player.replayCompletedClip(60_000L))
                repeat(2) {
                    player.seekTo(60_000L)
                    assertTrue(player.replayCompletedClip(60_000L))
                    assertEquals(0L, player.currentPosition)
                    assertTrue(player.playWhenReady)
                }
            }
            compose.onNodeWithText("Аниме 0").assertIsDisplayed()
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
            compose.onNodeWithText("Аниме 1").assertIsDisplayed()
        } finally {
            compose.runOnIdle { player.release() }
        }
    }

    @Test fun eitherEdgeBoostsOnlyWhileHeldAndReleasesOnSwipe() {
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>()).build()
        try {
            player.setPlaybackSpeed(1.25f)
            snapshot.playWhenReady = true
            showFeed(player)
            fun speed() = compose.runOnIdle { player.playbackParameters.speed }
            compose.onRoot().performTouchInput { click(Offset(width * 0.1f, centerY)) }
            assertEquals(0, toggles)
            for (edge in listOf(0.1f, 0.9f)) {
                compose.onRoot().performTouchInput { down(Offset(width * edge, height * 0.72f)) }
                compose.mainClock.advanceTimeBy(200)
                assertEquals(1.25f, speed())
                compose.mainClock.advanceTimeBy(200)
                assertEquals(2f, speed())
                compose.onNodeWithText("2×").assertIsDisplayed()
                if (edge > 0.5f) {
                    compose.onRoot().performTouchInput {
                        moveTo(Offset(width * edge, height * 0.55f), 40)
                        moveTo(Offset(width * edge, height * 0.15f), 80)
                    }
                    assertEquals(1.25f, speed())
                }
                compose.onRoot().performTouchInput { up() }
                assertEquals(1.25f, speed())
                compose.onNodeWithText("2×").assertDoesNotExist()
            }
            compose.onNodeWithText("Аниме 1").assertIsDisplayed()
            assertEquals(0, toggles)
        } finally {
            compose.runOnIdle { player.release() }
        }
    }

    @Test fun pauseCancelsEdgeHoldAndDoesNotRestartItOnResume() {
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>()).build()
        try {
            snapshot.playWhenReady = true
            showFeed(player)
            compose.onRoot().performTouchInput { down(Offset(width * 0.9f, centerY)) }
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithText("2×").assertIsDisplayed()
            compose.runOnIdle { snapshot.playWhenReady = false }
            compose.onNodeWithText("2×").assertDoesNotExist()
            compose.runOnIdle { snapshot.playWhenReady = true }
            compose.mainClock.advanceTimeBy(400)
            compose.runOnIdle { assertEquals(1f, player.playbackParameters.speed) }
            compose.onRoot().performTouchInput { up() }
            assertEquals(0, toggles)
        } finally {
            compose.runOnIdle { player.release() }
        }
    }

    @Test fun preparedClipKeepsItsPlayerViewAndTextureThroughHandoff() {
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        val first = ExoPlayer.Builder(context).build()
        val second = ExoPlayer.Builder(context).build()
        val pair = mutableStateOf(ShortsPlayers(first, second, activeIndex = 0, previewIndex = 1))
        val attached = mutableStateOf(true)
        lateinit var root: android.view.View
        try {
            compose.setContent {
                if (attached.value) {
                    root = LocalView.current.rootView
                    pager = rememberPagerState { feed.size }
                    ShortsPager(pager, feed, snapshot, true, {}, {}, {}, {}, {}) { index ->
                        ShortsPlayerSurface(pair.value.forPage(index), 1f, true)
                    }
                }
            }
            fun previewView() = root.allViews.filterIsInstance<PlayerView>().single { it.player === second }
            val before = compose.runOnIdle { previewView() }
            val texture = before.videoSurfaceView
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
            compose.runOnIdle {
                assertEquals(1, pager.settledPage)
                pair.value = pair.value.select(1).copy(previewIndex = 2)
            }
            compose.runOnIdle {
                assertSame(before, previewView())
                assertSame(texture, previewView().videoSurfaceView)
                assertNull(pair.value.forPage(0))
                assertSame(second, pair.value.active)
                assertSame(first, pair.value.forPage(2))
                pair.value = pair.value.select(0)
            }
            compose.runOnIdle {
                assertSame(before, previewView())
                assertSame(second, pair.value.forPage(1))
                assertSame(first, pair.value.active)
                assertNull(pair.value.forPage(2))
            }
        } finally {
            compose.runOnIdle { attached.value = false }
            compose.runOnIdle { first.release(); second.release() }
        }
    }

    @Test fun actionsFollowSettledPageEvenWhenLoadingAndGoingBack() {
        showFeed()
        val initial = bounds(0)
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        compose.runOnIdle { ready.value = false }
        assertEquals(initial, bounds(1))
        visibleAction("Открыть страницу аниме").performClick()
        assertEquals(feed[1], opened)
        compose.onNodeWithContentDescription("Перемотка").performTouchInput { click() }
        assertEquals(-1L, sought)
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        assertEquals(initial, bounds(2))
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.runOnIdle { ready.value = true }
        assertEquals(initial, bounds(1))
        compose.onNodeWithContentDescription("Перемотка").performTouchInput { click() }
        assertEquals(30_000L, sought)
        compose.onRoot().performTouchInput { click() }
        assertEquals(1, toggles)
    }
}
