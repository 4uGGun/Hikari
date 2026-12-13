package app.hikari.sources

import okhttp3.Interceptor
import okhttp3.Response

/** Reports only flags from the network exchange, after OkHttp has applied the cookie jar. */
internal class HikariSessionDiagnostics(
    private val loginHost: String,
    private val report: (String) -> Unit,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (response.code in setOf(403, 503) && request.url.host == loginHost) {
            val sentCookies = if (request.headers.values("Cookie").any { it.isNotBlank() }) "есть" else "нет"
            val challenge = if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) "да" else "нет"
            report("$loginHost: HTTP ${response.code}; cookies=$sentCookies; cf-challenge=$challenge")
        }
        return response
    }
}