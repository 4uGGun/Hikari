package app.hikari.sora

import android.app.Application
import android.content.Context
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WebViewSnifferLifecycleTest {
    private val looper get() = shadowOf(Looper.getMainLooper())
    private val context get() = RuntimeEnvironment.getApplication()

    private class BrowserView(context: Context, private val failStart: Boolean = false) : WebView(context) {
        val loads = mutableListOf<String>()
        var html: ValueCallback<String>? = null
        var stops = 0
        var destroys = 0

        override fun loadUrl(url: String, additionalHttpHeaders: Map<String, String>) {
            loads += url
            if (failStart) throw IllegalStateException("fixture failure")
        }
        override fun loadUrl(url: String) { loads += url }
        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            if (script == "document.documentElement.outerHTML") html = resultCallback
        }
        override fun stopLoading() { stops++ }
        override fun destroy() { destroys++ }
    }

    private fun success(value: String) = Json.parseToJsonElement(value).jsonObject["success"]?.jsonPrimitive?.booleanOrNull

    @Test fun deadRendererWhileAwaitingHtmlCompletesOnceWithoutNavigatingDeadView() {
        val views = mutableListOf<BrowserView>()
        val api = WebViewSniffer(context) { BrowserView(it).also(views::add) }
        val results = mutableListOf<String>()
        api.sniff(URL, """{"timeoutSeconds":1,"returnHTML":true,"returnCookies":false}""") { results += it }
        looper.idle()
        looper.idleFor(Duration.ofSeconds(1))
        val view = views.single()
        val late = requireNotNull(view.html)
        val gone = object : RenderProcessGoneDetail() {
            override fun didCrash() = true
            override fun rendererPriorityAtExit() = 0
        }
        assertTrue(view.webViewClient.onRenderProcessGone(view, gone))
        assertTrue(view.webViewClient.onRenderProcessGone(view, gone))
        late.onReceiveValue("\"late\"")
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals(1, results.size)
        assertEquals(false, success(results.single()))
        assertEquals(listOf(URL), view.loads)
        assertEquals(0, view.stops)
        assertEquals(1, view.destroys)
    }

    @Test fun normalCleanupAndInjectedStartupFailureBothReleaseExactlyOnce() {
        val views = mutableListOf<BrowserView>()
        val api = WebViewSniffer(context) {
            BrowserView(it, failStart = views.isEmpty()).also(views::add)
        }
        val results = mutableListOf<String>()
        repeat(2) {
            api.sniff(URL, """{"timeoutSeconds":1,"returnCookies":false}""") { results += it }
            looper.idle()
            looper.idleFor(Duration.ofSeconds(2))
        }
        assertEquals(listOf(false, true), results.map(::success))
        for (view in views) {
            assertEquals(listOf(URL), view.loads)
            assertEquals(1, view.stops)
            assertEquals(1, view.destroys)
        }
    }

    @Test fun neverAnsweredHtmlCallbackReleasesViewAndSnifferCapacity() {
        val views = mutableListOf<BrowserView>()
        val api = WebViewSniffer(context) { BrowserView(it).also(views::add) }
        val results = mutableListOf<String>()
        repeat(3) { api.sniff(URL, """{"timeoutSeconds":1,"returnHTML":true,"returnCookies":false}""") { results += it } }
        looper.idle()
        looper.idleFor(Duration.ofSeconds(3))
        api.sniff(URL, """{"timeoutSeconds":1,"returnCookies":false}""") { results += it }
        looper.idle()
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals(4, views.size)
        assertEquals(listOf(true, true, true, true), results.map(::success))
        assertTrue(views.all { it.destroys == 1 })
    }

    companion object { private const val URL = "https://example.test/fixture" }
}
