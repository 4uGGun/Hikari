package app.hikari.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.data.PlayerControl
import app.hikari.data.PlayerLayout
import app.hikari.data.PlayerZone
import app.hikari.ui.theme.HikariTheme
import com.github.takahirom.roborazzi.captureRoboImage
import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w860dp-h360dp-land-xhdpi")
class PlayerSeekControlsTest {
    @get:Rule val compose = createComposeRule()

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

    private fun bounds(label: String): Rect =
        compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    @Test fun bothSeekAnchorsMoveDownWithTheSliderWhenTheLastBottomControlDisappears() {
        var bottom by mutableStateOf(listOf(PlayerControl.Lock))
        var seekedTo = -1L
        val playback = Playback(1, 7, Video("https://a.example/7.mp4", "720p", 720), emptyMap(), 0, 0, 0)
        val state = PlayerState(status = null, playback = playback)
        val snapshot = PlaybackSnapshot().apply { duration = 120_000L; position = 30_000L }
        compose.setContent {
            val layout = PlayerLayout(mapOf(
                PlayerZone.SeekStart to listOf(PlayerControl.Settings),
                PlayerZone.SeekEnd to listOf(PlayerControl.Mute),
                PlayerZone.BottomEnd to bottom,
            ))
            val settings = AppSettings(playerLayout = layout, showSeekBar = true)
            HikariTheme(settings) {
                val env = ControlEnv(state, state.hosters.videoChoices(), snapshot, false, settings, "", false, NoActions,
                    onPlayPause = {}, onSeekBy = {}, onResize = {}, onPanel = {}, onLock = {},
                    onMute = {}, onRotate = {}, onToggleRemaining = {})
                Controls(env, showCenter = true, onSeekTo = { seekedTo = it }, onScrubbing = {})
            }
        }

        val left = bounds("Настройки плеера")
        val right = bounds("Выключить звук")
        val slider = bounds("Позиция воспроизведения")
        val lock = bounds("Заблокировать экран")
        val maxGap = with(compose.density) { 4.dp.toPx() } + 1f
        assertTrue("Unexpected space above slider: $left / $slider", slider.top - left.bottom in -1f..maxGap)
        assertEquals(left.bottom, right.bottom, 1f)
        compose.onRoot().captureRoboImage("build/screenshots/08p_seek_with_bottom.png")

        compose.runOnIdle { bottom = emptyList() }
        val lowered = bounds("Позиция воспроизведения")
        val delta = lowered.top - slider.top
        assertTrue("Slider did not take the bottom row's space", delta >= lock.height - 1f)
        assertEquals(delta, bounds("Настройки плеера").top - left.top, 1f)
        assertEquals(delta, bounds("Выключить звук").top - right.top, 1f)

        compose.onRoot().captureRoboImage("build/screenshots/08q_seek_without_bottom.png")
        compose.onNodeWithContentDescription("Позиция воспроизведения")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.75f) }
        assertEquals(90_000L, seekedTo)

        // A configured but unavailable control must not reserve a phantom bottom row.
        compose.runOnIdle { bottom = listOf(PlayerControl.Episodes) }
        assertEquals(lowered.top, bounds("Позиция воспроизведения").top, 1f)
        assertEquals(delta, bounds("Настройки плеера").top - left.top, 1f)
    }
}
