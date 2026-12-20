package app.hikari.data

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import app.hikari.net.DnsProvider
import app.hikari.net.NetSettings
import app.hikari.net.ProxyKind
import app.hikari.net.TunnelSourceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TunnelSourceSettingsPersistenceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun newRepository(scope: CoroutineScope): SettingsRepository {
        val files = folder.newFolder()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
        }
        return SettingsRepository(context, scope)
    }

    @Test fun previousSettingsImportAsNoFilterAndLaterEditsCannotOverwriteEachOther() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(15_000L) {
                val repo = newRepository(scope)
                repo.awaitLoaded()
                val old = buildJsonObject {
                    put("network", buildJsonObject {
                        put("t", "string")
                        put("v", """{"dns":"CLOUDFLARE","proxy":"HTTP","proxyHost":"proxy.example","proxyPort":8080,"tunnel":true,"tunnelConfig":"fixture only","tunnelName":"Fixture","torrents":true,"cfBypass":false}""")
                    })
                }
                assertEquals(1, repo.importJson(old))
                val before = repo.state.first { it.network.tunnelName == "Fixture" }.network
                assertEquals(TunnelSourceMode.ALL, before.tunnelSourceMode)
                assertTrue(before.tunnelSourceIds.isEmpty())
                assertEquals(DnsProvider.CLOUDFLARE, before.dns)
                assertEquals(ProxyKind.HTTP, before.proxy)
                assertTrue(before.torrents)
                assertFalse(before.cfBypass)

                // Two saves can originate from distinct tools/dialogs. Only their fields change.
                val ids = setOf(11L, 9_000_000_000L)
                repo.updateNetwork { it.copy(tunnelSourceMode = TunnelSourceMode.EXCLUDE, tunnelSourceIds = ids) }
                repo.updateNetwork { it.copy(proxyPort = 8181) }
                val changed = repo.state.first {
                    it.network.tunnelSourceMode == TunnelSourceMode.EXCLUDE && it.network.proxyPort == 8181
                }.network
                assertEquals(before.copy(tunnelSourceMode = TunnelSourceMode.EXCLUDE, tunnelSourceIds = ids,
                    proxyPort = 8181), changed)

                val second = newRepository(scope)
                second.awaitLoaded()
                assertEquals(1, second.importJson(repo.exportJson()))
                assertEquals(changed, second.state.first { it.network.tunnelName == "Fixture" }.network)
            }
        } finally { scope.cancel() }
    }

    @Test fun aSavedEmptyWhitelistIsNotNormalizedBackToAll() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(15_000L) {
                val first = newRepository(scope)
                first.awaitLoaded()
                first.updateNetwork { it.copy(tunnelSourceMode = TunnelSourceMode.INCLUDE, tunnelSourceIds = emptySet()) }
                first.state.first { it.network.tunnelSourceMode == TunnelSourceMode.INCLUDE }
                val imported = newRepository(scope)
                imported.awaitLoaded()
                assertEquals(1, imported.importJson(first.exportJson()))
                val rules = imported.state.first { it.network.tunnelSourceMode == TunnelSourceMode.INCLUDE }.network
                assertEquals(NetSettings(tunnelSourceMode = TunnelSourceMode.INCLUDE), rules)
            }
        } finally { scope.cancel() }
    }
}
