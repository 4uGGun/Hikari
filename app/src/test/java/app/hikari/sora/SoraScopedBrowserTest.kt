package app.hikari.sora

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SoraScopedBrowserTest {
    private val looper get() = shadowOf(Looper.getMainLooper())
    private val context get() = RuntimeEnvironment.getApplication()

    private class BrowserView(context: Context) : WebView(context) {
        var loads = 0
        var stops = 0
        var destroys = 0
        override fun loadUrl(url: String, additionalHttpHeaders: Map<String, String>) { loads++ }
        override fun loadUrl(url: String) { loads++ }
        override fun stopLoading() { stops++ }
        override fun destroy() { destroys++ }
    }

    private fun assertDenied(data: String) {
        val json = Json.parseToJsonElement(data).jsonObject
        assertEquals(false, json["success"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(SOURCE_WEBVIEW_ROUTE_ERROR, json["error"]?.jsonPrimitive?.contentOrNull)
        assertEquals("[]", json["requests"].toString())
        assertFalse(json.containsKey("cookies"))
    }

    @Test fun splitDeniedBeforeDelegateOrAtMainLooperHandoffNeverCreatesAView() {
        val allowed = AtomicBoolean(false)
        var calls = 0
        val delegate = SoraBrowser { _, _, _ -> calls++ }
        val denied = mutableListOf<String>()
        delegate.sniffWhenPermitted(TEST_URL, "{}", allowed::get, denied::add)
        assertEquals(0, calls)
        assertDenied(denied.single())

        val views = mutableListOf<BrowserView>()
        val api = WebViewSniffer(context) { BrowserView(it).also(views::add) }
        allowed.set(true)
        api.sniffWhenPermitted(TEST_URL, "{}", allowed::get, denied::add)
        allowed.set(false)
        looper.idle()
        assertTrue(views.isEmpty())
        assertEquals(2, denied.size)
        assertDenied(denied.last())
    }

    @Test fun changingRouteStopsAnActiveSessionAndDoesNotReturnOldObservations() {
        val allowed = AtomicBoolean(true)
        val views = mutableListOf<BrowserView>()
        val api = WebViewSniffer(context) { BrowserView(it).also(views::add) }
        val results = mutableListOf<String>()
        api.sniffWhenPermitted(TEST_URL, """{"timeoutSeconds":2,"returnCookies":false}""", allowed::get, results::add)
        looper.idle()
        val view = views.single()
        assertEquals(1, view.loads)
        assertTrue(results.isEmpty())
        val child = object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse("https://cdn.example/inside")
            override fun isForMainFrame() = false
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders(): Map<String, String> = emptyMap()
        }
        assertNull(view.webViewClient.shouldInterceptRequest(view, child))
        allowed.set(false)
        val rejected = view.webViewClient.shouldInterceptRequest(view, child)
        assertEquals(403, rejected?.statusCode)
        // Restoring policy cannot revive a session once it rejected an operation.
        allowed.set(true)
        looper.idleFor(Duration.ofSeconds(3))
        assertDenied(results.single())
        assertEquals(1, view.stops)
        assertEquals(1, view.destroys)
    }

    private companion object { const val TEST_URL = "https://video.example/episode" }
}
