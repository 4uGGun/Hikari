package app.hikari.ui.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Normal episode and Shorts entry points while the test application has no app container. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class PlayerIntentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun episodeAndShortsOpenTheSameInternalPlayerWithoutAnEngineSetting() {
        val episode = PlayerActivity.intent(context, 11L, 22L)
        val shorts = PlayerActivity.shortsIntent(context)
        for (intent in listOf(episode, shorts)) {
            val component = checkNotNull(intent.component)
            assertEquals(PlayerActivity::class.java.name, component.className)
            assertEquals(context.packageName, component.packageName)
            assertNotEquals(Intent.ACTION_VIEW, intent.action)
            assertNull(intent.data)
            @Suppress("DEPRECATION")
            assertFalse(context.packageManager.getActivityInfo(component, 0).exported)
        }
        assertEquals(11L, episode.getLongExtra("anime_id", -1L))
        assertEquals(22L, episode.getLongExtra("episode_id", -1L))
        assertEquals(setOf("anime_id", "episode_id"), episode.extras?.keySet())
        assertTrue(shorts.getBooleanExtra("shorts_mode", false))
    }

    @Test fun onlyTheStockPlayerIsRegisteredInTheApplicationManifest() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES)
        val activities = info.activities.orEmpty()
            .map { it.name }
            .filter { it.startsWith("app.hikari.ui.player.") }
        assertEquals(listOf(PlayerActivity::class.java.name), activities)
    }
}
