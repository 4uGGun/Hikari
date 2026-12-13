package app.hikari.browse

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.sources.HikariManifest
import app.hikari.sources.HikariSourceManager
import app.hikari.ui.settings.HikariSourcePreferences
import app.hikari.ui.theme.HikariTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h800dp-xhdpi")
class HikariSourceLoginSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun sourceWithOnlyLoginStillHasSettings() {
        val url = "https://login.example.org/sign-in"
        var opened: String? = null
        show(url) { opened = it }
        compose.onNodeWithText("Войти на сайт").assertExists()
        compose.onNodeWithText("login.example.org").assertExists()
        compose.onNodeWithText("Нет настроек").assertDoesNotExist()
        compose.onNodeWithText("Войти на сайт").performClick()
        compose.runOnIdle { assertEquals(url, opened) }
    }

    @Test
    fun disabledSourceExplainsHowToEnableLogin() {
        show("https://login.example.org/sign-in", enabled = false)
        compose.onNodeWithText("Включите источник, чтобы войти на login.example.org.").assertExists()
        compose.onNodeWithText("Войти на сайт").assertDoesNotExist()
    }

    @Test
    fun sourceWithoutSettingsOrLoginDoesNotShowLogin() {
        show(null)
        compose.onNodeWithText("Войти на сайт").assertDoesNotExist()
        compose.onNodeWithText("Нет настроек").assertExists()
    }

    private fun show(loginUrl: String?, enabled: Boolean = true, onLogin: (String) -> Unit = {}) {
        val manifest = HikariManifest(
            id = "example.login",
            name = "Пример",
            version = 1,
            apiVersion = 2,
            lang = "ru",
            domains = listOf("login.example.org"),
            loginUrl = loginUrl,
        )
        compose.setContent {
            HikariTheme(AppSettings()) {
                HikariSourcePreferences(
                    source = HikariSourceManager.Installed(manifest, enabled = enabled),
                    onBack = {},
                    onLogin = onLogin,
                    onSave = { _, _ -> },
                )
            }
        }
    }
}