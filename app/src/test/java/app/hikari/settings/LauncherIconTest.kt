package app.hikari.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.MainActivity
import app.hikari.TestApp
import app.hikari.ui.settings.LauncherIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [32, 35], application = TestApp::class)
class LauncherIconTest {
    @Test fun eachIconLaunchesHikariAndCanBeReset() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        assertEquals(LauncherIcon.Launcher01, LauncherIcon.current(context))
        val icons = mutableSetOf<Int>()
        for (icon in LauncherIcon.entries + LauncherIcon.Launcher01) {
            LauncherIcon.select(context, icon)
            assertEquals(icon, LauncherIcon.current(context))
            val launchers = pm.queryIntentActivities(intent, 0).map { it.activityInfo }
                .filterNot { it.name.startsWith("leakcanary.") } // Debug dependency has its own launcher.
            assertEquals(listOf(icon.component(context).className), launchers.map { it.name })
            val info = launchers.single()
            assertEquals(MainActivity::class.java.name, info.targetActivity)
            assertTrue(context.getDrawable(info.icon) is AdaptiveIconDrawable)
            icons.add(info.icon)
        }
        assertEquals(19, icons.size)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            pm.getComponentEnabledSetting(android.content.ComponentName(context, MainActivity::class.java)))
    }
}
