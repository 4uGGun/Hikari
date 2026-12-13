package app.hikari.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.Proxy

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class SystemVpnRoutingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val proxy = NetSettings(
        proxy = ProxyKind.HTTP,
        proxyHost = "proxy.example",
        proxyPort = 3128,
        torrents = true,
    )

    @After
    fun closeScope() = scope.cancel()

    @Test
    fun systemVpnSuppressesTheAppProxyOnStartup() {
        setVpnOnActiveNetwork()
        val setup = NetworkSetup(context, scope) { proxy }

        assertEquals(Proxy.NO_PROXY, setup.proxySelector.proxyFor("example.org"))
        assertNull(setup.torrentProxyUrl())
    }

    @Test
    fun systemVpnSuppressesWarpEvenIfItsLocalPortIsStillRunning() {
        setVpnOnActiveNetwork()
        val warp = proxy.copy(tunnel = true, tunnelConfig = "test", tunnelName = "WARP")
        val setup = NetworkSetup(context, scope) { warp }

        assertEquals(Proxy.NO_PROXY, setup.proxySelector.proxyFor("example.org"))
        assertNull(setup.torrentProxyUrl(state = TunnelState.Running(41000)))
    }

    @Test
    fun proxyAndTorrentRoutingResumeWhenSystemVpnDisconnects() {
        val setup = NetworkSetup(context, scope) { proxy }
        val torrentRoutes = mutableListOf<String?>()
        setup.torrentProxyChanges(MutableStateFlow(proxy)).onEach { torrentRoutes += it }.launchIn(scope)
        assertEquals(Proxy.Type.HTTP, setup.proxySelector.proxyFor("example.org").type())

        val vpnNetwork = setVpnOnActiveNetwork()
        val callback = shadowOf(connectivity).networkCallbacks.single()
        callback.onCapabilitiesChanged(vpnNetwork, checkNotNull(connectivity.getNetworkCapabilities(vpnNetwork)))
        assertEquals(Proxy.NO_PROXY, setup.proxySelector.proxyFor("example.org"))
        assertNull(setup.torrentProxyUrl())

        callback.onLost(vpnNetwork)
        assertEquals(Proxy.Type.HTTP, setup.proxySelector.proxyFor("example.org").type())
        assertEquals(listOf("http://proxy.example:3128", null, "http://proxy.example:3128"), torrentRoutes)
    }

    private fun setVpnOnActiveNetwork(): Network {
        val network = checkNotNull(connectivity.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(connectivity).setNetworkCapabilities(network, capabilities)
        return network
    }
}