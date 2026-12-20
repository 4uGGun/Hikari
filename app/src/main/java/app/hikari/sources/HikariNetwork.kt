package app.hikari.sources

import okhttp3.Dns
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException

/** This native source cannot safely use a remote-DNS tunnel without its public-address fence. */
internal class HikariRestrictedRouteException : IOException(
    "Этот источник не поддерживает выборочный туннель. Исключите его из туннеля или измените режим маршрутизации.",
)

/** Network access of a Hikari source, separate from the app's accounts, cookies and proxy. */
internal class HikariNetwork(
    private val domains: Set<String>?,
    private val routeAllowed: () -> Boolean = { true },
) {
    fun requireRoute() {
        if (runCatching { routeAllowed() }.getOrDefault(false) != true) throw HikariRestrictedRouteException()
    }
    fun requireUrl(value: String): HttpUrl {
        val url = value.toHttpUrlOrNull() ?: throw IOException("Нужна корректная HTTPS-ссылка")
        checkUrl(url)
        return url
    }

    fun client(
        base: OkHttpClient = OkHttpClient(),
        cookies: CookieJar = CookieJar.NO_COOKIES,
        sessionDiagnostics: Interceptor? = null,
        loginUserAgent: Interceptor? = null,
        cloudflareBypass: Interceptor? = null,
    ): OkHttpClient = base.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .cookieJar(cookies)
        .authenticator(okhttp3.Authenticator.NONE)
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .dns { host ->
            requireRoute()
            Dns.SYSTEM.lookup(host).also { addresses ->
                if (addresses.isEmpty() || addresses.any { !isPublic(it) }) {
                    throw UnknownHostException("Недопустимый адрес сервера")
                }
            }
        }
        .addInterceptor { chain ->
            requireRoute()
            val request = chain.request()
            checkUrl(request.url)
            val clean = request.newBuilder()
                .removeHeader("Host")
                .removeHeader("Cookie")
                .removeHeader("Proxy-Authorization")
                .build()
            chain.proceed(clean)
        }
        .apply { loginUserAgent?.let { addInterceptor(it) } }
        .apply { cloudflareBypass?.let { addInterceptor(it) } }
        .addNetworkInterceptor { chain ->
            requireRoute()
            chain.proceed(chain.request())
        }
        .apply { sessionDiagnostics?.let { addNetworkInterceptor(it) } }
        .build()

    private fun checkUrl(url: HttpUrl) {
        val host = url.host
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            '.' !in host || host.substringAfterLast('.').none { it in 'a'..'z' } ||
            host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") ||
            (domains != null && host !in domains)
        ) {
            throw IOException("Ссылка находится вне разрешённых HTTPS-доменов")
        }
    }

    companion object {
        internal fun isPublic(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress
            ) return false
            val bytes = address.address.map { it.toInt() and 255 }
            val a = bytes[0]
            val b = bytes[1]
            val c = bytes[2]
            return if (bytes.size == 4) {
                a in 1..223 && a != 127 &&
                    !(a == 100 && b in 64..127) &&
                    !(a == 169 && b == 254) &&
                    !(a == 192 && (b == 168 || b == 0 && c in setOf(0, 2) || b == 88 && c == 99)) &&
                    !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
                    !(a == 203 && b == 0 && c == 113)
            } else {
                a in 0x20..0x3f &&
                    !(a == 0x20 && (b == 0x02 || b == 0x01 && (c < 2 || c == 0x0d && bytes[3] == 0xb8)))
            }
        }
    }
}