package app.hikari.sources

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the untagged enqueue path used by Hikari.fetch, not native QuickJS execution. */
class HikariCloudflareAsyncTest {
    @Test
    fun untaggedAsyncFetchGetsRetriedResponse() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val solves = AtomicInteger()
            val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) {
                solves.incrementAndGet()
                true
            }
            val client = OkHttpClient.Builder().addInterceptor(bypass).build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            server.enqueue(MockResponse.Builder().code(200).body("results").build())
            try {
                client.newCall(Request.Builder().url(server.url("/search")).build()).await().use {
                    assertEquals(200, it.code)
                    assertEquals("results", it.body.string())
                }
                assertEquals(1, solves.get())
                assertEquals(2, server.requestCount)
                server.takeRequest()
                assertEquals("WebView-UA", server.takeRequest().headers["User-Agent"])
            } finally {
                bypass.close()
            }
        }
    }

    @Test
    fun secondChallengeDoesNotStartAnotherCheck() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val solves = AtomicInteger()
            val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) {
                solves.incrementAndGet()
                true
            }
            val client = OkHttpClient.Builder().addInterceptor(bypass).build()
            repeat(2) { server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build()) }
            try {
                client.newCall(Request.Builder().url(server.url("/search")).build()).await().use {
                    assertEquals(403, it.code)
                }
                assertEquals(1, solves.get())
                assertEquals(2, server.requestCount)
            } finally {
                bypass.close()
            }
        }
    }

    @Test
    fun failedCheckPreservesOriginalResponse() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) { false }
            val client = OkHttpClient.Builder().addInterceptor(bypass).build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").body("challenge").build())
            try {
                client.newCall(Request.Builder().url(server.url("/search")).build()).await().use {
                    assertEquals(403, it.code)
                    assertEquals("challenge", it.body.string())
                }
                assertEquals(1, server.requestCount)
            } finally {
                bypass.close()
            }
        }
    }

    @Test
    fun disabledBypassDoesNotSolve() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val solves = AtomicInteger()
            val bypass = HikariCloudflareBypass({ false }, { "WebView-UA" }, {}, this) {
                solves.incrementAndGet()
                true
            }
            val client = OkHttpClient.Builder().addInterceptor(bypass).build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            try {
                client.newCall(Request.Builder().url(server.url("/search")).build()).await().use {
                    assertEquals(403, it.code)
                }
                assertEquals(0, solves.get())
                assertEquals(1, server.requestCount)
            } finally {
                bypass.close()
            }
        }
    }

    @Test
    fun retryLoadsFreshCookiesFromJar() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cookie = java.util.concurrent.atomic.AtomicReference("old-synthetic")
            val jar = object : CookieJar {
                override fun loadForRequest(url: HttpUrl): List<Cookie> =
                    listOf(Cookie.Builder().name("cf_clearance").value(cookie.get()).hostOnlyDomain(url.host).build())
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            }
            val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) {
                cookie.set("new-synthetic")
                true
            }
            val client = OkHttpClient.Builder().cookieJar(jar).addInterceptor(bypass).build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            server.enqueue(MockResponse.Builder().code(200).build())
            try {
                client.newCall(Request.Builder().url(server.url("/search")).build()).await().use {
                    assertEquals(200, it.code)
                }
                assertEquals("cf_clearance=old-synthetic", server.takeRequest().headers["Cookie"])
                assertEquals("cf_clearance=new-synthetic", server.takeRequest().headers["Cookie"])
            } finally {
                bypass.close()
            }
        }
    }

    @Test
    fun parallelChallengesShareOneCheck() = runBlocking {
        val solves = AtomicInteger()
        val exchanges = AtomicInteger()
        val firstExchanges = CountDownLatch(2)
        val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) {
            solves.incrementAndGet()
            delay(100)
            true
        }
        val client = OkHttpClient.Builder().addInterceptor(bypass).addInterceptor { chain ->
            val index = exchanges.incrementAndGet()
            if (index <= 2) {
                firstExchanges.countDown()
                check(firstExchanges.await(5, TimeUnit.SECONDS))
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (index <= 2) 403 else 200).message("")
                .body("response".toResponseBody())
                .apply { if (index <= 2) header("cf-mitigated", "challenge") }.build()
        }.build()
        try {
            suspend fun request() = client.newCall(Request.Builder().url("https://example.com/search").build())
                .await().use { it.code }
            val first = async { request() }
            val second = async { request() }
            assertEquals(200, first.await())
            assertEquals(200, second.await())
            assertEquals(1, solves.get())
            assertEquals(4, exchanges.get())
        } finally {
            bypass.close()
        }
    }

    @Test
    fun nonGetCheckUsesRootAndPreservesOriginalRequest() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val challengeUrls = java.util.concurrent.CopyOnWriteArrayList<HttpUrl>()
            val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) {
                challengeUrls.add(it)
                true
            }
            val client = OkHttpClient.Builder().addInterceptor(bypass).build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            server.enqueue(MockResponse.Builder().code(200).build())
            val url = server.url("/search?query=example")
            val body = okhttp3.FormBody.Builder().add("query", "example").build()
            try {
                client.newCall(Request.Builder().url(url).post(body).build()).await().use {
                    assertEquals(200, it.code)
                }
                assertEquals(listOf(server.url("/")), challengeUrls)
                repeat(2) {
                    val sent = server.takeRequest()
                    assertEquals("POST", sent.method)
                    assertEquals("/search?query=example", sent.target)
                }
            } finally {
                bypass.close()
            }
        }
    }

    @Test
    fun cancellingLastHttpCallStopsCheck() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val bypass = HikariCloudflareBypass({ true }, { "WebView-UA" }, {}, this) {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
            val client = OkHttpClient.Builder().addInterceptor(bypass).build()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            val caller = async {
                client.newCall(Request.Builder().url(server.url("/search")).build()).await().close()
            }
            try {
                withTimeout(5_000) { started.await() }
                caller.cancel()
                caller.join()
                withTimeout(5_000) { stopped.await() }
                assertTrue(stopped.isCompleted)
                assertEquals(1, server.requestCount)
            } finally {
                caller.cancel()
                bypass.close()
            }
        }
    }
}