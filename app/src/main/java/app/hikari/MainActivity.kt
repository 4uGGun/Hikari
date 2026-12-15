package app.hikari

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.hikari.ui.DeepLink
import app.hikari.ui.HikariApp
import app.hikari.ui.theme.HikariLook
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.theme.rememberIsDark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val deepLink = MutableStateFlow<DeepLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val launchSplash = LaunchSplash(splash)
        // After a configuration change the same intent would be handled twice.
        if (savedInstanceState == null) handleIntent(intent)
        val crash = CrashHandler.consume(this)
        val settings = container.settings
        if (settings.isLoaded) {
            showContent(crash, launchSplash)
        } else {
            // The settings file is still being read: the splash stays until the first frame has the user's look.
            var shown = false
            splash.setKeepOnScreenCondition { !shown }
            lifecycleScope.launch {
                settings.awaitLoaded()
                showContent(crash, launchSplash)
                shown = true
            }
        }
    }

    private fun showContent(crash: String?, launchSplash: LaunchSplash) {
        // The first frame already has the user's roundness and card size (HikariTheme keeps them in step later).
        container.settings.current.let {
            HikariLook.cornerScale = it.theme.corners
            HikariLook.cardScale = it.cardSize.scale
            HikariLook.posterScore = it.posterScore
            HikariLook.posterSubtitle = it.posterSubtitle
            HikariLook.grid = it.grid
            HikariLook.details = it.details
        }
        setContent {
            val settings by container.settings.state.collectAsStateWithLifecycle()
            val dark = rememberIsDark(settings)
            DisposableEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            val link by deepLink.collectAsStateWithLifecycle()
            HikariTheme(settings) {
                launchSplash.Apply(this@MainActivity, settings.amoled, settings.theme.motion)
                HikariApp(
                    crashLog = crash,
                    deepLink = link,
                    onDeepLinkConsumed = { deepLink.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getStringExtra(app.hikari.updates.UpdateNotifier.EXTRA_OPEN) == app.hikari.updates.UpdateNotifier.OPEN_UPDATES) {
            intent.removeExtra(app.hikari.updates.UpdateNotifier.EXTRA_OPEN)
            deepLink.value = DeepLink.Updates
            return
        }
        if (intent?.action != Intent.ACTION_VIEW) return
        val data: Uri = intent.data ?: return
        val link = DeepLink.parse(data.toString()) { runCatching { data.getQueryParameter("url") }.getOrNull() }
        if (link != null) {
            deepLink.value = link
        } else {
            app.hikari.util.Diag.w("DeepLink", "Неизвестная ссылка: ${data.toString().take(200)}")
        }
    }
}
