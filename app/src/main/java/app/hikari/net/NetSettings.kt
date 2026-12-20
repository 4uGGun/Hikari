package app.hikari.net

import kotlinx.serialization.Serializable

/**
 * «Настройки → Сеть»: how Hikari reaches the internet. One of three ways, the strongest wins: the tunnel
 * (WireGuard / AmneziaWG, WARP), else the proxy, else straight — with [dns] for the names when going straight.
 */
@Serializable
data class NetSettings(
    val dns: DnsProvider = DnsProvider.SYSTEM,
    /** [DnsProvider.CUSTOM]: the address of a DNS-over-HTTPS server («https://dns.example/dns-query»). */
    val customDoh: String = "",
    val proxy: ProxyKind = ProxyKind.NONE,
    val proxyHost: String = "",
    val proxyPort: Int = 1080,
    val proxyUser: String = "",
    val proxyPassword: String = "",
    /** Enable the built-in tunnel. [tunnelSourceMode] limits only identified source requests. */
    val tunnel: Boolean = false,
    /** The tunnel configuration: the text of a WireGuard / AmneziaWG «.conf». */
    val tunnelConfig: String = "",
    /** What the configuration is called: «WARP», the file name. */
    val tunnelName: String = "",
    /** Torrents (the built-in TorrServer: trackers and peers) go through the tunnel or the proxy too. */
    val torrents: Boolean = false,
    /** A Cloudflare "checking your browser" page is solved in an invisible WebView (the FlareSolverr way, built in). */
    val cfBypass: Boolean = true,
    /** No filtering by default, including settings written before source routing existed. */
    val tunnelSourceMode: TunnelSourceMode = TunnelSourceMode.ALL,
    /** Installed source IDs, not names, hosts, or extension URLs. Ignored in [TunnelSourceMode.ALL]. */
    val tunnelSourceIds: Set<Long> = emptySet(),
) {
    val tunnelActive: Boolean get() = tunnel && tunnelConfig.isNotBlank()
    val proxyActive: Boolean get() = !tunnelActive && proxy != ProxyKind.NONE && proxyHost.isNotBlank() && proxyPort in 1..65535

    /** The system VPN takes precedence without changing the user's saved settings or DNS choice. */
    internal fun forSystemVpn(active: Boolean): NetSettings =
        if (active && (tunnelActive || proxyActive)) copy(tunnel = false, proxy = ProxyKind.NONE) else this

    /** The DoH address in use; null - the system DNS. */
    val dohUrl: String?
        get() = when (dns) {
            DnsProvider.SYSTEM -> null
            DnsProvider.CUSTOM -> customDoh.trim().takeIf { it.startsWith("https://") }
            else -> dns.url
        }
}

/** Only requests attributed to routable sources use these lists, never system-wide VPN traffic. */
@Serializable
enum class TunnelSourceMode {
    ALL, INCLUDE, EXCLUDE,
}

/** DNS-over-HTTPS servers: the names are asked over HTTPS, so the provider cannot swap the answer. */
enum class DnsProvider(val title: String, val url: String?, val bootstrap: List<String>) {
    SYSTEM("Системный", null, emptyList()),
    CLOUDFLARE("Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111")),
    GOOGLE("Google", "https://dns.google/dns-query", listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888")),
    ADGUARD("AdGuard", "https://unfiltered.adguard-dns.com/dns-query", listOf("94.140.14.140", "94.140.14.141")),
    QUAD9("Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
    CUSTOM("Свой", null, emptyList()),
}

enum class ProxyKind(val title: String) {
    NONE("Нет"),
    SOCKS5("SOCKS5"),
    HTTP("HTTP"),
}
