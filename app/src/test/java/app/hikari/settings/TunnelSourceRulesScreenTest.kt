package app.hikari.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.net.NetSettings
import app.hikari.net.TunnelSourceMode
import app.hikari.net.TunnelState
import app.hikari.ui.settings.NetworkScreenContent
import app.hikari.ui.settings.SettingsContent
import app.hikari.ui.settings.TunnelSourceOption
import app.hikari.ui.theme.HikariTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class TunnelSourceRulesScreenTest {
    @get:Rule val compose = createComposeRule()

    private var network by mutableStateOf(NetSettings())
    private var inNetwork by mutableStateOf(false)
    private var saves = 0
    private val sourceRow = "Источники через туннель"
    private val options = listOf(
        TunnelSourceOption(301L, "AniZone", "Sora"),
        TunnelSourceOption(401L, "Yami Anime", "Aniyomi"),
    )

    private fun openSettings() {
        compose.setContent {
            HikariTheme(AppSettings(network = network)) {
                if (inNetwork) {
                    NetworkScreenContent(
                        net = network, tunnelState = TunnelState.Off, systemVpn = false, sourceOptions = options,
                        onBack = { inNetwork = false }, save = { saves++; network = it(network) },
                        checkNetwork = { error("Do not start a network check") },
                        generateWarp = { error("Do not request a real VPN configuration") },
                        vpnIsActive = { false },
                    )
                } else {
                    SettingsContent(settings = AppSettings(network = network), repo = null,
                        onOpenRepos = {}, onOpenAbout = {}, onOpenJournal = {}, onClearImages = {}, onCleanup = {},
                        onClearCookies = {}, onOpenNetwork = { inNetwork = true })
                }
            }
        }
        compose.onNodeWithText("Сеть").performClick()
        compose.onNodeWithText(sourceRow).performClick()
    }

    @Test fun settingsEntryLetsUserSaveWhitelistOfInstalledSourceIdsAndDisableFilterAgain() {
        openSettings()
        compose.onNodeWithText("Белый список").performClick()
        compose.onNodeWithText("Белый список пуст:", substring = true).assertIsDisplayed()
        compose.onNodeWithText("AniZone").performClick()
        assertEquals(0, saves)
        compose.onNodeWithText("Сохранить").performClick()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(TunnelSourceMode.INCLUDE, network.tunnelSourceMode)
            assertEquals(setOf(301L), network.tunnelSourceIds)
            assertFalse(network.tunnel) // choosing sources is not consent to start a tunnel
        }
        compose.onNodeWithText(sourceRow).performClick()
        compose.onNodeWithText("Без фильтра").performClick()
        compose.onNodeWithText("Сохранить").performClick()
        compose.runOnIdle {
            assertEquals(2, saves)
            assertEquals(TunnelSourceMode.ALL, network.tunnelSourceMode)
            assertEquals(setOf(301L), network.tunnelSourceIds) // retained but ignored
        }
    }

    @Test fun emptyBlacklistAndCancellationBothKeepExpectedBehavior() {
        openSettings()
        compose.onNodeWithText("Чёрный список").performClick()
        compose.onNodeWithText("Чёрный список пуст:", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Сохранить").performClick()
        compose.runOnIdle {
            assertEquals(TunnelSourceMode.EXCLUDE, network.tunnelSourceMode)
            assertTrue(network.tunnelSourceIds.isEmpty())
        }
        compose.onNodeWithText(sourceRow).performClick()
        compose.onNodeWithText("Yami Anime").performClick()
        compose.onNodeWithText("Отмена").performClick()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertTrue(network.tunnelSourceIds.isEmpty())
        }
    }
}
