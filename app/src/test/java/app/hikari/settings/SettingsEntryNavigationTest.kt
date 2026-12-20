package app.hikari.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.ui.settings.SettingsCategory
import app.hikari.ui.settings.SettingsContent
import app.hikari.ui.theme.HikariTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class SettingsEntryNavigationTest {
    @get:Rule val compose = createComposeRule()

    private val destinations = mutableListOf<String>()

    private fun showSettings() {
        compose.setContent {
            HikariTheme(AppSettings()) {
                SettingsContent(
                    settings = AppSettings(), repo = null,
                    onOpenRepos = {}, onOpenAbout = {}, onOpenJournal = { destinations += "journal" },
                    onClearImages = {}, onCleanup = {}, onClearCookies = {},
                    onOpenTheme = { destinations += "theme-editor" },
                    onOpenCategory = { destinations += it.name },
                )
            }
        }
    }

    @Test fun launcherIconsOpenTheirOwnSettingsGroup() {
        showSettings()
        compose.onNodeWithText("Иконка приложения").performClick()
        compose.runOnIdle { assertEquals(listOf("ICON"), destinations) }
    }

    @Test fun appearanceOpensOnlyTheThemeEditor() {
        showSettings()
        compose.onNodeWithText("Оформление").performClick()
        compose.runOnIdle { assertEquals(listOf("theme-editor"), destinations) }
    }

    @Test fun diagnosticsOpensTheJournalWithoutAnIntermediateScreen() {
        showSettings()
        compose.onNodeWithText(SettingsCategory.APP.title).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("journal"), destinations) }
    }

    @Test fun shortsModesAreNotInGlobalSettings() {
        showSettings()
        compose.onNodeWithText("Shorts").assertDoesNotExist()
        for (title in listOf("Онгоинги", "Лучшее", "Случайное")) {
            compose.onNodeWithText(title).assertDoesNotExist()
        }
    }

    @Test fun retiredEngineChooserIsNotInSettings() {
        showSettings()
        compose.onNodeWithText("Движок воспроизведения").assertDoesNotExist()
        compose.onNodeWithText("Плеер").assertDoesNotExist()
    }

    @Test fun catalogStillOpensItsOwnSettingsGroup() {
        showSettings()
        compose.onNodeWithText("Каталог и профиль").performClick()
        compose.runOnIdle { assertEquals(listOf(SettingsCategory.CATALOG.name), destinations) }
    }
}
