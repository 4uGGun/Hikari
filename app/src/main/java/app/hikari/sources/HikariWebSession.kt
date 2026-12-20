package app.hikari.sources

import android.webkit.CookieManager
import androidx.webkit.CookieManagerCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import kotlin.coroutines.resume

/** A separate browser profile per installed package and login host. No access to the default profile. */
internal class HikariWebSession private constructor(
    val profileName: String,
    val host: String,
    val cookies: CookieManager,
    private val webViewAllowed: () -> Boolean,
) : CookieJar {
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!matches(url)) return emptyList()
        return cookies.getCookie(url.toString()).orEmpty().split(';').mapNotNull { token ->
            val name = token.substringBefore('=', "").trim()
            val value = token.substringAfter('=', "").trim()
            if (name.isEmpty()) null else Cookie.parse(url, "$name=$value")
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!matches(url)) return
        cookies.filter { it.domain == host }.forEach { this.cookies.setCookie(url.toString(), it.toString()) }
    }

    fun isRouteAllowed(): Boolean = webViewAllowed()

    fun allowsNavigation(url: String): Boolean = isRouteAllowed() && url.toHttpUrlOrNull()?.let(::matches) == true

    /** Whether the profile already holds a cookie with this name for the host (the value is not read out). */
    fun hasCookie(url: HttpUrl, name: String): Boolean =
        matches(url) && loadForRequest(url).any { it.name == name }

    /** Internal comparison only: neither cookie values nor their fingerprints are exposed to scripts or logs. */
    fun clearanceFingerprint(url: HttpUrl): String? {
        if (!matches(url)) return null
        val value = loadForRequest(url).firstOrNull { it.name == "cf_clearance" }?.value
            ?.takeIf { it.isNotBlank() } ?: return null
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /**
     * Removes only clearance cookies applicable to this URL, preserving their actual domain/path.
     * Called on the main thread. Without attribute metadata, guessing a deletion scope is unsafe.
     */
    suspend fun removeClearance(url: HttpUrl): Boolean {
        if (!matches(url)) return false
        fun hasClearance(): Boolean = cookies.getCookie(url.toString()).orEmpty().split(';')
            .any { it.substringBefore('=').trim() == "cf_clearance" }

        if (!hasClearance()) return true
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) return false
        val information = CookieManagerCompat.getCookieInfo(cookies, url.toString())
            .filter { it.substringBefore(';').substringBefore('=').trim() == "cf_clearance" }
        if (information.isEmpty()) return false

        // Preflight every scope before writing anything. Partition keys are not exposed by this API.
        val deletions = information.map { value ->
            if (value.split(';').drop(1).any { it.substringBefore('=').trim().equals("Partitioned", true) }) {
                return false
            }
            val cookie = Cookie.parse(url, value) ?: return false
            if (cookie.name != "cf_clearance" || !cookie.matches(url)) return false
            Cookie.Builder().name(cookie.name).value("").expiresAt(0L).path(cookie.path).apply {
                if (cookie.hostOnly) hostOnlyDomain(cookie.domain) else domain(cookie.domain)
                if (cookie.secure) secure()
                if (cookie.httpOnly) httpOnly()
            }.build().toString()
        }.distinct()

        for (deletion in deletions) {
            val accepted = suspendCancellableCoroutine<Boolean> { continuation ->
                cookies.setCookie(url.toString(), deletion) { result ->
                    if (continuation.isActive) continuation.resume(result)
                }
            }
            if (!accepted) return false
        }
        cookies.flush()
        return !hasClearance()
    }

    private fun matches(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.host == host && url.username.isEmpty() && url.password.isEmpty()

    companion object {
        /** Called on the main thread. An unsupported WebView must never fall back to shared cookies. */
        fun open(sourceId: Long, url: HttpUrl, webViewAllowed: () -> Boolean = { true }): HikariWebSession? {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return null
            val digest = MessageDigest.getInstance("SHA-256").digest(url.host.toByteArray(Charsets.UTF_8))
            val name = "hikari-source-$sourceId-" + digest.take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
            val cookies = ProfileStore.getInstance().getOrCreateProfile(name).cookieManager
            return HikariWebSession(name, url.host, cookies, webViewAllowed)
        }
    }
}
