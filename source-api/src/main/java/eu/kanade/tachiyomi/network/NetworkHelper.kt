package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.IgnoreGzipInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Authenticator
import okhttp3.Cache
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.brotli.BrotliInterceptor
import java.io.File
import java.net.ProxySelector
import java.util.concurrent.TimeUnit

/**
 * Shared HTTP stack for the app and for extensions (binary-compatible with extensions-lib).
 * [dns], [proxySelector] and [proxyAuthenticator] — the network settings of the app (DNS-over-HTTPS, a proxy, the
 * tunnel): they are asked on every connection, so a change applies without new clients ([evictConnections]).
 */
class NetworkHelper(
    private val context: Context,
    private val userAgentProvider: () -> String = { DEFAULT_USER_AGENT },
    private val dns: Dns = Dns.SYSTEM,
    private val proxySelector: ProxySelector? = null,
    private val proxyAuthenticator: Authenticator = Authenticator.NONE,
    /** Whether the Cloudflare challenge is solved in a WebView; asked on every challenge, so a change applies at once. */
    private val cloudflareBypass: () -> Boolean = { true },
) {

    val cookieJar = AndroidCookieJar()

    private fun clientBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(2, TimeUnit.MINUTES)
        .cache(Cache(directory = File(context.cacheDir, "network_cache"), maxSize = 5L * 1024 * 1024))
        .addInterceptor(UncaughtExceptionInterceptor())
        .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
        .addNetworkInterceptor(IgnoreGzipInterceptor())
        .addNetworkInterceptor(BrotliInterceptor)
        .dns(dns)
        .proxyAuthenticator(proxyAuthenticator)
        .apply { proxySelector?.let { proxySelector(it) } }

    private val nonCloudflareLazy = lazy { clientBuilder().build() }
    val nonCloudflareClient: OkHttpClient by nonCloudflareLazy

    private val clientLazy = lazy {
        clientBuilder()
            .addInterceptor(CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider, cloudflareBypass))
            .build()
    }
    val client: OkHttpClient by clientLazy

    /** Drops the open connections: after a change of the network settings new ones go the new way. */
    fun evictConnections() {
        if (nonCloudflareLazy.isInitialized()) nonCloudflareClient.connectionPool.evictAll()
        if (clientLazy.isInitialized()) client.connectionPool.evictAll()
    }

    /** Cancels in-flight calls before switching away from an app-managed proxy. */
    fun cancelCalls() {
        if (nonCloudflareLazy.isInitialized()) nonCloudflareClient.dispatcher.cancelAll()
        if (clientLazy.isInitialized()) client.dispatcher.cancelAll()
    }

    @Deprecated("The regular client handles Cloudflare by default", ReplaceWith("client"))
    @Suppress("UNUSED")
    val cloudflareClient: OkHttpClient
        get() = client

    fun defaultUserAgentProvider(): String = userAgentProvider().trim().ifEmpty { DEFAULT_USER_AGENT }

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"
    }
}
