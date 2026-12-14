package app.hikari

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.data.AppSettings
import app.hikari.data.PlayerControl
import app.hikari.data.PlayerLayout
import app.hikari.data.PlayerZone
import app.hikari.ui.player.EditorPick
import app.hikari.ui.player.PlayerActions
import app.hikari.ui.player.PlayerLayoutEditor
import app.hikari.ui.theme.HikariTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The lists of the button editor: a swipe scrolls them, only a long press picks a button up. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w860dp-h360dp-land-xhdpi")
class PlayerLayoutEditorTest {
    @get:Rule
    val compose = createComposeRule()

    private object NoActions : PlayerActions {
        override fun back() = Unit
        override fun next() = Unit
        override fun prev() = Unit
        override fun playEpisode(id: Long) = Unit
        override fun selectVideo(hoster: Int, video: Int) = Unit
        override fun loadHoster(hoster: Int) = Unit
        override fun loadAllHosters() = Unit
        override fun retry() = Unit
        override fun openWebView(url: String) = Unit
        override fun enterPip() = Unit
        override val pipSupported = true
        override fun setSubtitleScale(scale: Float) = Unit
        override var brightness: Float = -1f
    }

    /** Everything of the top bar but «Ещё» sits in «Ещё»: twelve buttons, more than the panel shows. */
    private fun openLongList() {
        val top = PlayerLayout.Default.items(PlayerZone.Top) - PlayerControl.More
        val layout = top.fold(PlayerLayout.Default) { l, c -> l.insert(c, null, 0) }
        compose.setContent {
            HikariTheme(AppSettings(amoled = true)) {
                PlayerLayoutEditor(
                    settings = AppSettings(playerLayout = layout),
                    actions = NoActions,
                    onBack = null,
                    onClose = {},
                    initialPick = EditorPick.MORE,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Ещё: 12").assertExists()
    }

    @Test
    fun swipeScrollsTheList() {
        openLongList()
        val before = compose.onNodeWithContentDescription("Видео и качество").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithContentDescription("Озвучка").performTouchInput { swipeUp(startY = centerY, endY = centerY - 240f, durationMillis = 250) }
        compose.waitForIdle()
        val after = compose.onNodeWithContentDescription("Видео и качество").fetchSemanticsNode().boundsInRoot.top
        assertTrue("the list did not scroll: $before -> $after", after < before - 50f)
        // Nothing was picked up: the buttons are all still in «Ещё».
        compose.onNodeWithContentDescription("Ещё: 12").assertExists()
        compose.onAllNodesWithContentDescription("Озвучка").assertCountEquals(1)
    }

    @Test
    fun longPressPicksAButtonUp() {
        openLongList()
        val row = compose.onNodeWithContentDescription("Видео и качество")
        val from = row.fetchSemanticsNode().boundsInRoot
        val target = compose.onNodeWithContentDescription("В центре").fetchSemanticsNode().boundsInRoot
        row.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        row.performTouchInput {
            val to = target.center - from.topLeft
            repeat(10) { i -> moveTo(center + (to - center) * ((i + 1) / 10f)) }
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Ещё: 11").assertExists()
        // Now on the player, in the center (drawn there as a big icon), and no longer in the list.
        val placed = compose.onNodeWithContentDescription("Видео и качество").fetchSemanticsNode().boundsInRoot
        val center = compose.onNodeWithContentDescription("В центре").fetchSemanticsNode().boundsInRoot
        assertTrue("not in the center: $placed / $center", center.contains(placed.center))
    }
}
