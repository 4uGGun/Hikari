package app.hikari

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.widget.ImageView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.core.splashscreen.SplashScreen
import app.hikari.data.Motion
import app.hikari.ui.theme.Hikari
import kotlinx.coroutines.delay

// Android can persist only a compiled style for the next launch. Match custom palettes by colour.
private data class SplashStyle(val dark: Int, val light: Int, val black: Int)

private val splashStyles = listOf(
    SplashStyle(R.style.Theme_Hikari_Splash_Sky, R.style.Theme_Hikari_Splash_Sky_Light, R.style.Theme_Hikari_Splash_Sky_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Sakura, R.style.Theme_Hikari_Splash_Sakura_Light, R.style.Theme_Hikari_Splash_Sakura_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Neon, R.style.Theme_Hikari_Splash_Neon_Light, R.style.Theme_Hikari_Splash_Neon_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Manga, R.style.Theme_Hikari_Splash_Manga_Light, R.style.Theme_Hikari_Splash_Manga_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Midnight, R.style.Theme_Hikari_Splash_Midnight_Light, R.style.Theme_Hikari_Splash_Midnight_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Sunset, R.style.Theme_Hikari_Splash_Sunset_Light, R.style.Theme_Hikari_Splash_Sunset_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Matcha, R.style.Theme_Hikari_Splash_Matcha_Light, R.style.Theme_Hikari_Splash_Matcha_Black),
    SplashStyle(R.style.Theme_Hikari_Splash_Terminal, R.style.Theme_Hikari_Splash_Terminal_Light, R.style.Theme_Hikari_Splash_Terminal_Black),
)

internal fun Context.splashStyle(dark: Boolean, amoled: Boolean, accent: Int, background: Int): Int {
    val attributes = intArrayOf(android.R.attr.colorAccent, androidx.core.splashscreen.R.attr.windowSplashScreenBackground)
    return splashStyles.map { style ->
        when {
            !dark -> style.light
            amoled -> style.black
            else -> style.dark
        }
    }.minBy { id ->
        val colors = obtainStyledAttributes(id, attributes)
        val score = distance(colors.getColor(0, 0), accent) + distance(colors.getColor(1, 0), background)
        colors.recycle()
        score
    }
}

private fun distance(a: Int, b: Int): Int {
    val r = Color.red(a) - Color.red(b)
    val g = Color.green(a) - Color.green(b)
    val blue = Color.blue(a) - Color.blue(b)
    return r * r + g * g + blue * blue
}

internal class LaunchSplash(splash: SplashScreen) {
    private var background: Int? = null
    private var accent: Int? = null
    private var duration = 180L

    init {
        splash.setOnExitAnimationListener { provider ->
            // The static vector is an ImageView on both Android and AndroidX.
            background?.let { provider.view.setBackgroundColor(it) }
            accent?.let { (provider.iconView as? ImageView)?.setColorFilter(it) }
            if (duration == 0L) provider.remove()
            else provider.view.animate().alpha(0f).setDuration(duration).withEndAction { provider.remove() }.start()
        }
    }

    @Composable
    fun Apply(activity: Activity, amoled: Boolean, motion: Motion) {
        val colors = Hikari.colors
        val bg = MaterialTheme.colorScheme.background.toArgb()
        // Use the final accent, not intermediate colours during the theme editor animation.
        val tint = MaterialTheme.colorScheme.tertiary.toArgb()
        val style = remember(colors.isDark, amoled, tint, bg) {
            if (Build.VERSION.SDK_INT >= 31) activity.splashStyle(colors.isDark, amoled, tint, bg) else null
        }
        SideEffect {
            background = bg
            accent = tint
            duration = when (motion) {
                Motion.NORMAL -> 180L
                Motion.FAST -> 90L
                Motion.OFF -> 0L
            }
        }
        if (Build.VERSION.SDK_INT >= 31 && style != null) {
            LaunchedEffect(style) {
                // Avoid a system write for every step of a colour picker drag.
                delay(200)
                activity.splashScreen.setSplashScreenTheme(style)
            }
        }
    }
}
