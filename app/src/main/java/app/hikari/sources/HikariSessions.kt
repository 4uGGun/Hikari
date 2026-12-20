package app.hikari.sources

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * The browser profiles of one installed package, one per host ([HikariWebSession]). The login profile is opened at
 * start; the Cloudflare bypass opens a profile for a challenged host on demand. One cookie jar for the whole client.
 */
internal class HikariSessions(
    private val sourceId: Long,
    private val webViewAllowed: () -> Boolean = { true },
) : CookieJar {
    private val byHost = ConcurrentHashMap<String, HikariWebSession>()

    fun get(host: String): HikariWebSession? = byHost[host]

    fun has(host: String): Boolean = byHost.containsKey(host)

    fun isWebViewAllowed(): Boolean = runCatching { webViewAllowed() }.getOrDefault(false)

    /** Called on the main thread. Null when the WebView has no separate profiles. */
    fun open(url: HttpUrl): HikariWebSession? =
        byHost[url.host] ?: HikariWebSession.open(sourceId, url, ::isWebViewAllowed)?.also { byHost[url.host] = it }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        byHost[url.host]?.loadForRequest(url) ?: emptyList()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        byHost[url.host]?.saveFromResponse(url, cookies)
    }
}