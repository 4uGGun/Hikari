package app.hikari.net

import app.hikari.util.Diag
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The names of hosts as «Настройки → Сеть» says: the system DNS or a DNS-over-HTTPS server. A DoH server out of
 * reach does not leave the app without the internet: the system DNS answers then.
 */
class AppDns(private val settings: () -> NetSettings) : Dns {
    private val resolvers = ConcurrentHashMap<String, Dns>()
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    /** A plain client for the DoH requests themselves (no proxy, no app DNS: the server's own addresses). */
    private val bootstrapClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val url = settings().dohUrl ?: return Dns.SYSTEM.lookup(hostname)
        if (WgConfig.isIp(hostname)) return Dns.SYSTEM.lookup(hostname)
        val key = "$url|$hostname"
        cache[key]?.let { (until, list) -> if (until > System.currentTimeMillis()) return list }
        return try {
            resolver(url).lookup(hostname).also { cache[key] = System.currentTimeMillis() + CACHE_MS to it }
        } catch (e: IOException) {
            Diag.w(TAG, "DoH $hostname: ${e.message}; системный DNS")
            Dns.SYSTEM.lookup(hostname)
        }
    }

    /** Forgets the answers: after a change of the server. */
    fun clear() = cache.clear()

    private fun resolver(url: String): Dns = resolvers.getOrPut(url) {
        val preset = DnsProvider.entries.firstOrNull { it.url == url }
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url(url.toHttpUrl())
            .includeIPv6(true)
            .apply {
                // The server's own name would need a DNS of its own: the presets come with their addresses.
                if (preset != null) bootstrapDnsHosts(preset.bootstrap.map { InetAddress.getByName(it) })
            }
            .build()
    }

    private companion object {
        const val TAG = "Network"
        const val CACHE_MS = 5 * 60_000L
    }
}

/**
 * Where the connections of Hikari go: the tunnel (its SOCKS5 on 127.0.0.1), the user's proxy, or straight. The
 * phone itself and the home network (TorrServer, a NAS) are always straight.
 */
class AppProxySelector(
    private val settings: () -> NetSettings,
    /** The port of the running tunnel, waiting a little while it starts; null — none. */
    private val tunnelPort: () -> Int?,
) : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> = listOf(proxyFor(uri?.host))

    fun proxyFor(host: String?): Proxy {
        if (host == null || isLocal(host)) return Proxy.NO_PROXY
        val s = settings()
        return routeProxy(host, s, if (s.tunnelActive) tunnelPort() else null)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit

    companion object {
        private val LOOPBACK = byteArrayOf(127, 0, 0, 1)

        /** A port nothing listens on. */
        private const val DEAD_PORT = 9

        internal fun unavailableProxy(): Proxy =
            Proxy(Proxy.Type.SOCKS, InetSocketAddress(InetAddress.getByAddress(LOOPBACK), DEAD_PORT))

        internal fun routeProxy(host: String?, s: NetSettings, port: Int?, bypassLocal: Boolean = true): Proxy {
            if (host == null || bypassLocal && isLocal(host)) return Proxy.NO_PROXY
            if (s.tunnelActive) {
                // Refuse to fall back to another route while the selected tunnel starts or fails.
                return if (port == null) unavailableProxy()
                else Proxy(Proxy.Type.SOCKS, InetSocketAddress(InetAddress.getByAddress(LOOPBACK), port))
            }
            if (s.proxyActive) {
                val type = if (s.proxy == ProxyKind.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP
                return Proxy(type, InetSocketAddress.createUnresolved(s.proxyHost.trim(), s.proxyPort))
            }
            return Proxy.NO_PROXY
        }

        private val PRIVATE_V4 = Regex("""^(127\.|10\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.)\d""")

        /** The phone and the home network, by the name alone (no DNS is asked for it). */
        fun isLocal(host: String): Boolean {
            val h = host.trim('[', ']').lowercase()
            return h == "localhost" || h.endsWith(".local") || PRIVATE_V4.containsMatchIn(h) ||
                h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") && ':' in h || h.startsWith("fd") && ':' in h
        }
    }
}

/** The login of the user's HTTP proxy, sent when it asks for one (once: a wrong password is not retried forever). */
class AppProxyAuthenticator(private val settings: () -> NetSettings) : Authenticator {
    override fun authenticate(route: okhttp3.Route?, response: okhttp3.Response): okhttp3.Request? {
        val s = settings()
        if (!s.proxyActive || s.proxy != ProxyKind.HTTP || s.proxyUser.isEmpty()) return null
        val proxy = route?.proxy ?: return null
        val address = proxy.address() as? InetSocketAddress ?: return null
        if (proxy.type() != Proxy.Type.HTTP || address.port != s.proxyPort ||
            !address.hostString.equals(s.proxyHost.trim().trim('[', ']'), ignoreCase = true)) return null
        if (response.request.header("Proxy-Authorization") != null) return null
        return response.request.newBuilder()
            .header("Proxy-Authorization", Credentials.basic(s.proxyUser, s.proxyPassword))
            .build()
    }

    companion object {
        /** SOCKS5 logins go through the Java authenticator: installed once, answers for the user's proxy only. */
        fun installSocks(settings: () -> NetSettings, tunnelPort: () -> Int? = { null }) {
            java.net.Authenticator.setDefault(object : java.net.Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    val s = settings()
                    // Non-selected sources can still use the ordinary proxy while AWG runs.
                    // Never give that proxy's credentials to the local AmneziaWG SOCKS endpoint.
                    val ordinary = s.copy(tunnel = false)
                    if (!ordinary.proxyActive || ordinary.proxy != ProxyKind.SOCKS5 || ordinary.proxyUser.isEmpty()) return null
                    if (requestingPort == tunnelPort() && AppProxySelector.isLocal(requestingHost.orEmpty())) return null
                    // Android/OpenJDK use the six-argument Authenticator callback for SOCKS5.
                    // It reports SERVER, so authorize by the socket protocol and exact proxy endpoint.
                    val host = requestingHost?.trim()?.trim('[', ']')
                    if (!requestingProtocol.equals("SOCKS5", ignoreCase = true) || requestingPort != ordinary.proxyPort ||
                        !host.equals(ordinary.proxyHost.trim().trim('[', ']'), ignoreCase = true)) return null
                    return PasswordAuthentication(s.proxyUser, s.proxyPassword.toCharArray())
                }
            })
        }
    }
}
