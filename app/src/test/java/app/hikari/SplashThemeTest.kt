package app.hikari

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.data.ThemePresets
import app.hikari.ui.theme.resolveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class)
class SplashThemeTest {
    private val context = ApplicationProvider.getApplicationContext<TestApp>()

    @Test fun systemSplashMatchesEveryPreset() {
        for (theme in ThemePresets) for ((dark, amoled) in listOf(false to false, true to false, true to true)) {
            val palette = resolveTheme(theme, dark, amoled)
            val accent = palette.colors.accent.toArgb()
            val bg = palette.scheme.background.toArgb()
            val style = context.splashStyle(dark, amoled, accent, bg)
            val wrapped = ContextThemeWrapper(context, style)
            val attrs = wrapped.obtainStyledAttributes(intArrayOf(
                android.R.attr.windowSplashScreenBackground, android.R.attr.windowSplashScreenAnimatedIcon,
            ))
            val what = "${theme.name}, dark=$dark, amoled=$amoled"
            assertEquals(what, bg, attrs.getColor(0, 0))
            assertEquals(what, R.drawable.ic_splash, attrs.getResourceId(1, 0))
            val logo = requireNotNull(attrs.getDrawable(1))
            attrs.recycle()
            val bitmap = Bitmap.createBitmap(288, 288, Bitmap.Config.ARGB_8888)
            logo.setBounds(0, 0, 288, 288)
            logo.draw(Canvas(bitmap))
            assertEquals(what, accent, bitmap.getPixel(144, 144))
        }
    }

    @Test fun logoFitsCircularMask() {
        val wrapped = ContextThemeWrapper(context, R.style.Theme_Hikari_Splash)
        val logo = requireNotNull(wrapped.getDrawable(R.drawable.ic_splash))
        val bitmap = Bitmap.createBitmap(288, 288, Bitmap.Config.ARGB_8888)
        logo.setBounds(0, 0, 288, 288)
        logo.draw(Canvas(bitmap))
        var visible = 0
        for (x in 0 until 288) for (y in 0 until 288) {
            if (bitmap.getPixel(x, y) == 0) continue
            visible++
            val dx = x - 143.5
            val dy = y - 143.5
            assertTrue(dx * dx + dy * dy <= 96 * 96)
        }
        assertTrue(visible > 4000)
    }
}
