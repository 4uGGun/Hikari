package app.hikari.net

import android.content.Context
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import app.hikari.util.Diag
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.util.concurrent.Executor

/**
 * «Настройки → Сеть» at work: the DNS, the proxy and the tunnel of every client of the app (they all come from
 * [NetworkHelper]) and of WebView. [settings] — the current settings; [changes] — the same as they change.
 */
class NetworkSetup(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: () -> NetSettings,
) {
    val dns = AppDns(settings)

    val tunnel = Tunnel(context, scope) { host ->
        val list = dns.lookup(host)
        (list.firstOrNull { it is Inet4Address } ?: list.first()).hostAddress ?: host
    }

    val systemVpnActive = observeSystemVpn(context, scope)
    private val effectiveSettings = { settings().forSystemVpn(systemVpnActive.value) }

    val proxySelector = AppProxySelector(effectiveSettings) { tunnel.port() }
    val proxyAuthenticator = AppProxyAuthenticator(effectiveSettings)

    /**
     * The proxy the built-in TorrServer goes through, as its ProxyURL wants it («socks5://127.0.0.1:41000»); null —
     * straight («Торренты через туннель» off, or neither the tunnel nor a proxy is on). A tunnel that does not run
     * gives a port nothing listens on: the torrents stop rather than go around it.
     */
    fun torrentProxyUrl(s: NetSettings = settings(), state: TunnelState = tunnel.state.value): String? =
        torrentProxy(s.forSystemVpn(systemVpnActive.value), state)

    /** The proxy of the torrents as the settings, tunnel, or system VPN changes. */
    fun torrentProxyChanges(changes: Flow<NetSettings>): Flow<String?> =
        combine(changes, tunnel.state, systemVpnActive) { s, t, vpn ->
            torrentProxy(s.forSystemVpn(vpn), t)
        }.distinctUntilChanged()


    /** WebView was given a proxy: it is taken back when none is needed. */
    private var webViewProxy: String? = null

    /** Follows the settings: starts and stops the tunnel, drops the connections made the old way. */
    fun start(network: NetworkHelper, changes: Flow<NetSettings>) {
        AppProxyAuthenticator.installSocks(effectiveSettings)
        scope.launch {
            var wasUsingAppRoute = false
            // A new handshake is not a change: only the tunnel coming up (or going) is.
            val tunnelPort = tunnel.state.map { (it as? TunnelState.Running)?.port }.distinctUntilChanged()
            combine(changes.distinctUntilChanged(), tunnelPort, systemVpnActive, ::Triple).collect { (saved, port, vpn) ->
                val s = saved.forSystemVpn(vpn)
                tunnel.apply(s.tunnelConfig.takeIf { s.tunnelActive })
                if (vpn && wasUsingAppRoute) network.cancelCalls()
                wasUsingAppRoute = s.tunnelActive || s.proxyActive
                dns.clear()
                network.evictConnections()
                val rule = when {
                    s.tunnelActive -> port?.let { "127.0.0.1:$it" }
                    s.proxyActive && s.proxy == ProxyKind.HTTP -> "${s.proxyHost.trim()}:${s.proxyPort}"
                    s.proxyActive -> "socks5://${s.proxyHost.trim()}:${s.proxyPort}"
                    else -> null
                }
                setWebViewProxy(rule)
            }
        }
    }

    private suspend fun setWebViewProxy(rule: String?) {
        if (rule == webViewProxy) return
        withContext(Dispatchers.Main) {
            try {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return@withContext
                val direct = Executor { it.run() }
                if (rule == null) {
                    ProxyController.getInstance().clearProxyOverride(direct) {}
                } else {
                    val config = ProxyConfig.Builder()
                        .addProxyRule(rule)
                        .addBypassRule("127.0.0.1")
                        .addBypassRule("localhost")
                        .addBypassRule("<local>")
                        .build()
                    ProxyController.getInstance().setProxyOverride(config, direct) {}
                }
                webViewProxy = rule
            } catch (e: Throwable) {
                // No WebView on the phone, or an old one: the app still works, the pages of WebView go straight.
                Diag.w("Network", "WebView: прокси не задан: ${e.message}")
                webViewProxy = rule
            }
        }
    }
}

/** [NetworkSetup.torrentProxyUrl] of the settings [s] and the tunnel [state]. */
internal fun torrentProxy(s: NetSettings, state: TunnelState): String? {
    if (!s.torrents) return null
    if (s.tunnelActive) return "socks5://127.0.0.1:" + ((state as? TunnelState.Running)?.port ?: 9)
    if (!s.proxyActive) return null
    val scheme = if (s.proxy == ProxyKind.HTTP) "http" else "socks5"
    fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    val login = if (s.proxyUser.isEmpty()) "" else enc(s.proxyUser) + ":" + enc(s.proxyPassword) + "@"
    val host = s.proxyHost.trim().let { if (':' in it) "[$it]" else it }
    return "$scheme://$login$host:${s.proxyPort}"
}
