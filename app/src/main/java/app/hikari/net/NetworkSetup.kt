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
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.util.concurrent.Executor
import java.util.concurrent.ConcurrentHashMap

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

    val proxySelector = AppProxySelector(effectiveSettings) { tunnel.portFor(effectiveSettings().tunnelConfig) }
    val proxyAuthenticator = AppProxyAuthenticator(effectiveSettings)

    private val sourceBindings = ConcurrentHashMap<Long, SourceRouteBinding>()

    internal fun bindSource(base: OkHttpClient, sourceId: Long): OkHttpClient =
        sourceBindings.computeIfAbsent(sourceId) {
            SourceRouteBinding(effectiveSettings,
                { tunnel.runningPortFor(effectiveSettings().tunnelConfig) }, it,
                waitForTunnelPort = { tunnel.portFor(effectiveSettings().tunnelConfig) })
        }.bind(base)

    internal fun filteredSourceRouting(): Boolean = effectiveSettings().filteredTunnel

    internal fun requiresSourceTunnel(sourceId: Long): Boolean =
        effectiveSettings().let { it.filteredTunnel && it.allowsTunnelFor(sourceId) }

    /** Android WebView and TorrServer each have one process-wide route, not a per-source route. */
    internal fun sourceWebViewAllowed(@Suppress("UNUSED_PARAMETER") sourceId: Long): Boolean =
        !effectiveSettings().filteredTunnel

    internal fun sourceTorrentAllowed(@Suppress("UNUSED_PARAMETER") sourceId: Long?): Boolean =
        !effectiveSettings().filteredTunnel

    /** .hikari intentionally has separate, public-address-only DNS/HTTPS policy.
     * It is not in the supported source set and must not be sent over an unverified remote resolver.
     * The blacklist's implicit default only covers supported source kinds. */
    internal fun restrictedSourceAllowed(sourceId: Long): Boolean {
        val s = effectiveSettings()
        return !s.filteredTunnel || s.tunnelSourceMode != TunnelSourceMode.INCLUDE ||
            sourceId !in s.tunnelSourceIds
    }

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
        AppProxyAuthenticator.installSocks(effectiveSettings) { (tunnel.state.value as? TunnelState.Running)?.port }
        scope.launch {
            var previous: Triple<NetSettings, Int?, Boolean>? = null
            var wasUsingAppRoute = false
            // A new handshake is not a change: only the tunnel coming up (or going) is.
            val tunnelPort = tunnel.state.map { (it as? TunnelState.Running)?.port }.distinctUntilChanged()
            combine(changes.distinctUntilChanged(), tunnelPort, systemVpnActive, ::Triple).collect { (saved, port, vpn) ->
                val s = saved.forSystemVpn(vpn)
                val route = Triple(s, port, vpn)
                val before = previous
                previous = route
                // Cancel old-policy requests before reconfiguring their route. Bringing up the
                // first tunnel port is not a filter change; admitted reads waiting for it can continue.
                if (before != null && (before.first != s || before.third != vpn ||
                    before.second != null && before.second != port)) {
                    sourceBindings.values.forEach(SourceRouteBinding::invalidate)
                }
                tunnel.apply(s.tunnelConfig.takeIf { s.tunnelActive })
                if (vpn && wasUsingAppRoute) network.cancelCalls()
                wasUsingAppRoute = s.tunnelActive || s.proxyActive
                dns.clear()
                network.evictConnections()
                val rule = when {
                    s.tunnelActive -> "127.0.0.1:" + (tunnel.runningPortFor(s.tunnelConfig) ?: 9)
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
