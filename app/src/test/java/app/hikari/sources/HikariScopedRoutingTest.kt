package app.hikari.sources

import eu.kanade.tachiyomi.animesource.model.SEpisode
import java.net.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class HikariScopedRoutingTest {
    @Test fun nativeSourceDynamicallyRejectsIncompatibleRouteBeforeScriptAndBeforeMediaNetwork() {
        val allowed = AtomicBoolean(true)
        val policy = HikariNetwork(setOf("example.org"), allowed::get)
        var invoked = 0
        val manifest = HikariManifest("org.example.scope", "Fixture", 1, 1, "ru", listOf("example.org"))
        val source = HikariSource(manifest, policy) { method, _ ->
            assertEquals("streams", method)
            invoked++
            """[{"url":"https://example.org/v.mp4"}]"""
        }
        val ep = SEpisode.create().apply { url = "first" }
        val mediaRequest = Request.Builder().url("https://example.org/v.mp4").build()
        assertEquals(Proxy.NO_PROXY, source.mediaClient.proxy)
        assertFalse(source.mediaClient.followRedirects)
        assertFalse(source.mediaClient.followSslRedirects)
        assertSame(SocketFactory.getDefault(), source.mediaClient.socketFactory)
        assertEquals(mediaRequest.url.toString(), runBlocking { source.getVideoList(ep).single().videoUrl })
        allowed.set(false)
        val script = assertThrows(HikariRestrictedRouteException::class.java) {
            runBlocking { source.getVideoList(ep) }
        }
        val media = assertThrows(HikariRestrictedRouteException::class.java) {
            source.mediaClient.newCall(mediaRequest).execute().close()
        }
        assertEquals(script.message, media.message)
        assertTrue(media.message.orEmpty().contains("выборочный туннель"))
        assertEquals(1, invoked)
        allowed.set(true)
        assertEquals(mediaRequest.url.toString(), runBlocking { source.getVideoList(ep).single().videoUrl })
        assertEquals(2, invoked)
        assertThrows(java.io.IOException::class.java) { policy.requireUrl("https://foreign.invalid/v.mp4") }
        val installer = HikariNetwork(null)
        installer.requireRoute()
        assertEquals("https://example.org/file.hikari".toHttpUrl(), installer.requireUrl("https://example.org/file.hikari"))
    }

    @Test fun browserPolicyCanChangeWithoutChangingNativeHttpFence() {
        val allowBrowser = AtomicBoolean(true)
        val holder = HikariSessions(42, allowBrowser::get)
        assertTrue(holder.isWebViewAllowed())
        allowBrowser.set(false)
        assertFalse(holder.isWebViewAllowed())
        HikariNetwork(setOf("example.org")).requireRoute()
        allowBrowser.set(true)
        assertTrue(holder.isWebViewAllowed())
    }
}
