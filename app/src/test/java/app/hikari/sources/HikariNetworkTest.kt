package app.hikari.sources

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class HikariNetworkTest {
    private val policy = HikariNetwork(setOf("example.org", "cdn.example.org"))

    @Test
    fun permitsExactDeclaredHttpsHosts() {
        assertEquals("example.org", policy.requireUrl("https://EXAMPLE.org/search?q=anime").host)
        assertEquals("cdn.example.org", policy.requireUrl("https://cdn.example.org/video.mp4").host)
    }

    @Test
    fun rejectsUndeclaredHostsAndUnsafeUrlForms() {
        for (url in listOf(
            "http://example.org/",
            "https://other.example.org/",
            "https://example.org.invalid/",
            "https://127.0.0.1/",
            "https://user:password@example.org/",
            "https://example.org:8443/",
            "file:///sdcard/video.mp4",
        )) {
            assertThrows(url, IOException::class.java) { policy.requireUrl(url) }
        }
    }

    @Test
    fun mediaAndPluginRequestsShareTheSameHostCheck() {
        val client = policy.client(OkHttpClient())
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url("https://undeclared.invalid/video.mp4").build()).execute().close()
        }
    }

    @Test
    fun forbiddenResponseReportsOnlyWhetherTheNetworkRequestSentCookies() {
        MockWebServer().use { server ->
            server.start()
            val reports = mutableListOf<String>()
            val url = server.url("/forum/tracker.php?nm=not-for-journal")
            val client = OkHttpClient.Builder()
                .cookieJar(object : CookieJar {
                    override fun loadForRequest(url: HttpUrl): List<Cookie> = listOf(
                        Cookie.Builder().hostOnlyDomain(url.host).name("test_session").value("synthetic-secret").build(),
                    )

                    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
                })
                .addNetworkInterceptor(HikariSessionDiagnostics(url.host) { reports.add(it) })
                .build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(403, it.code) }
            assertEquals("test_session=synthetic-secret", server.takeRequest().headers["Cookie"])
            assertEquals(listOf("${url.host}: HTTP 403; cookies=есть; cf-challenge=да"), reports)
        }
    }

    @Test
    fun serviceUnavailableResponseReportsChallengeWithoutExposingResponseData() {
        MockWebServer().use { server ->
            server.start()
            val reports = mutableListOf<String>()
            val url = server.url("/forum/tracker.php?nm=not-for-journal")
            val client = OkHttpClient.Builder()
                .addNetworkInterceptor(HikariSessionDiagnostics(url.host) { reports.add(it) })
                .build()
            server.enqueue(
                MockResponse.Builder()
                    .code(503)
                    .addHeader("cf-mitigated", "challenge")
                    .addHeader("Set-Cookie", "diagnostic_fixture=not-for-journal; Path=/")
                    .body("Response body must not appear in the journal")
                    .build(),
            )
            client.newCall(Request.Builder().url(url).build()).execute().use {
                assertEquals(503, it.code)
            }
            assertEquals(
                listOf("${url.host}: HTTP 503; cookies=нет; cf-challenge=да"),
                reports,
            )
        }
    }

    @Test
    fun loginHostRequestsUseTheWebViewUserAgentAndOtherHostsKeepTheirOwn() {
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/login")
            val scriptUa = "Script-UA"
            fun client(host: String) = OkHttpClient.Builder()
                .addInterceptor(HikariLoginUserAgent({ it == host }, "WebView-UA"))
                .build()
            fun request() = Request.Builder().url(url).header("User-Agent", scriptUa).build()

            server.enqueue(MockResponse.Builder().code(200).build())
            client(url.host).newCall(request()).execute().close()
            assertEquals("WebView-UA", server.takeRequest().headers["User-Agent"])

            server.enqueue(MockResponse.Builder().code(200).build())
            client("another.example").newCall(request()).execute().close()
            assertEquals(scriptUa, server.takeRequest().headers["User-Agent"])
        }
    }

    @Test
    fun reportsMissingCookiesButIgnoresSuccessfulResponsesAndOtherHosts() {
        MockWebServer().use { server ->
            server.start()
            val reports = mutableListOf<String>()
            val url = server.url("/forum/tracker.php")
            val client = OkHttpClient.Builder()
                .addNetworkInterceptor(HikariSessionDiagnostics(url.host) { reports.add(it) })
                .addNetworkInterceptor(HikariSessionDiagnostics("another.example") { reports.add(it) })
                .build()
            val request = Request.Builder().url(url).build()
            server.enqueue(MockResponse.Builder().code(200).build())
            client.newCall(request).execute().use { assertEquals(200, it.code) }
            assertEquals(emptyList<String>(), reports)

            server.enqueue(MockResponse.Builder().code(403).build())
            client.newCall(request).execute().use { assertEquals(403, it.code) }
            assertEquals(listOf("${url.host}: HTTP 403; cookies=нет; cf-challenge=нет"), reports)
        }
    }
}