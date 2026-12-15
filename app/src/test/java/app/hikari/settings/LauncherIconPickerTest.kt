package app.hikari.settings

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.ui.settings.LauncherIcon
import app.hikari.ui.settings.SettingsCategory
import app.hikari.ui.settings.SettingsContent
import app.hikari.ui.theme.HikariTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class LauncherIconPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pickLastAndRestoreDefault() {
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        compose.setContent {
            HikariTheme(AppSettings()) {
                Surface {
                    SettingsContent(AppSettings(), null, onOpenRepos = {}, onOpenAbout = {}, onOpenJournal = {},
                        onClearImages = {}, onCleanup = {}, onClearCookies = {}, category = SettingsCategory.ICON, onBack = {})
                }
            }
        }
        val first = compose.onNodeWithContentDescription("Стандартная иконка")
        val last = compose.onNodeWithContentDescription("Иконка 19")
        fun waitForSelection(description: String) {
            compose.waitUntil(5000) {
                compose.onAllNodes(hasContentDescription(description) and isSelected()).fetchSemanticsNodes().size == 1
            }
        }
        waitForSelection("Стандартная иконка")
        compose.onRoot().captureRoboImage("build/screenshots/launcher-icons.png")
        last.performClick()
        waitForSelection("Иконка 19")
        compose.waitUntil(5000) { LauncherIcon.current(context) == LauncherIcon.Launcher19 }
        last.assertIsSelected()
        first.performClick()
        waitForSelection("Стандартная иконка")
        compose.waitUntil(5000) { LauncherIcon.current(context) == LauncherIcon.Launcher01 }
        first.assertIsSelected()
    }
}
