package app.hikari.sources

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sends requests to hosts with a browser profile ([HikariWebSession]) with the User-Agent of that WebView.
 * Cloudflare binds `cf_clearance` to the User-Agent that passed the check, so a different one gets HTTP 403 again.
 */
internal class HikariLoginUserAgent(
    private val hasSession: (host: String) -> Boolean,
    private val userAgent: String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!hasSession(request.url.host)) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", userAgent).build())
    }
}