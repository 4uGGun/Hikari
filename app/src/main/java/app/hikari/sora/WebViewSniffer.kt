package app.hikari.sora

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.hikari.util.Diag
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** `networkFetch` for Sora modules: opens the page in an invisible WebView and records every request it makes. */
class WebViewSniffer(
    private val context: Context,
    private val createView: (Context) -> WebView = { WebView(it) },
) : SoraBrowser {
    private val main = Handler(Looper.getMainLooper())
    private val active = AtomicInteger()

    private class Options(
        val timeoutMs: Long,
        val headers: Map<String, String>,
        val cutoff: String?,
        val returnHtml: Boolean,
        val returnCookies: Boolean,
        val clickSelectors: List<String>,
        val waitForSelectors: List<String>,
        val maxWaitMs: Long,
        val htmlContent: String?,
    )

    private fun parse(json: String): Options {
        val o = SoraResults.parseElement(json) as? JsonObject ?: JsonObject(emptyMap())
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
        fun d(k: String, def: Double) = (o[k] as? JsonPrimitive)?.doubleOrNull ?: def
        fun b(k: String, def: Boolean) = (o[k] as? JsonPrimitive)?.booleanOrNull ?: def
        fun list(k: String) = (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()
        return Options(
            timeoutMs = (d("timeoutSeconds", 10.0).coerceIn(1.0, 30.0) * 1000).toLong(),
            headers = (o["headers"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty(),
            cutoff = s("cutoff"),
            returnHtml = b("returnHTML", false),
            returnCookies = b("returnCookies", true),
            clickSelectors = list("clickSelectors"),
            waitForSelectors = list("waitForSelectors"),
            maxWaitMs = (d("maxWaitTime", 5.0).coerceIn(0.0, 20.0) * 1000).toLong(),
            htmlContent = s("htmlContent"),
        )
    }

    override fun sniff(url: String, optionsJson: String, done: (resultJson: String) -> Unit) =
        sniffWhenPermitted(url, optionsJson, { true }, done)

    override fun sniffWhenPermitted(url: String, optionsJson: String, permitted: () -> Boolean, done: (String) -> Unit) {
        if (!soraBrowserPermitted(permitted)) return done(soraBrowserFailure(url, SOURCE_WEBVIEW_ROUTE_ERROR))
        val options = parse(optionsJson)
        if (active.incrementAndGet() > MAX_ACTIVE) {
            active.decrementAndGet()
            done(failure(url, "Слишком много одновременных networkFetch"))
            return
        }
        val posted = main.post {
            val session = Session(url, options, permitted) { result ->
                active.decrementAndGet()
                done(result)
            }
            runCatching { session.start() }.onFailure {
                Diag.w("Sora", "networkFetch: WebView недоступен", it)
                session.fail("WebView недоступен")
            }
        }
        if (!posted) {
            active.decrementAndGet()
            done(failure(url, "WebView недоступен"))
        }
    }

    private fun failure(url: String, error: String) = buildJsonObject {
        put("originalUrl", url)
        put("requests", JsonArray(emptyList()))
        put("success", false)
        put("error", error)
    }.toString()

    private inner class Session(
        val url: String,
        val options: Options,
        val permitted: () -> Boolean,
        val done: (String) -> Unit,
    ) {
        // A separate Handler lets cleanup remove only this session's scheduled work.
        private val callbacks = Handler(Looper.getMainLooper())
        private val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val clicked = mutableListOf<String>()
        private val waitResults = linkedMapOf<String, Boolean>()
        private var webView: WebView? = null
        // "Finishing" ends page interaction but can still be waiting for HTML.
        // "Completed" is the owner's exactly-once handoff; the main looper owns it.
        @Volatile private var finishing = false
        private var completed = false
        private var interacted = false
        @Volatile private var cutoffUrl: String? = null
        private val routeRevoked = AtomicBoolean()
        private val routeMonitor = object : Runnable {
            override fun run() {
                if (completed) return
                if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
                callbacks.postDelayed(this, ROUTE_CHECK_MS)
            }
        }

        // Policy may change between the module call and this main-looper session.
        // Once revoked, never resume an old view or return its observed requests/cookies.
        private fun routeAllowed(): Boolean {
            if (!routeRevoked.get() && !soraBrowserPermitted(permitted)) routeRevoked.set(true)
            return !routeRevoked.get()
        }

        @SuppressLint("SetJavaScriptEnabled")
        fun start() {
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            val wv = createView(context)
            webView = wv
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                blockNetworkImage = true
                options.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.let { userAgentString = it.value }
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
            wv.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (routeAllowed()) return false
                    callbacks.post { fail(SOURCE_WEBVIEW_ROUTE_ERROR) }
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (!routeAllowed()) {
                        if (!finishing) callbacks.post { fail(SOURCE_WEBVIEW_ROUTE_ERROR) }
                        return WebResourceResponse(
                            "text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    synchronized(requests) {
                        if (finishing) return null
                        val u = request.url.toString()
                        if (requests.size < MAX_REQUESTS) requests += u
                        val cut = options.cutoff
                        if (cut != null && cutoffUrl == null && u.contains(cut)) {
                            cutoffUrl = u
                            callbacks.post { finish() }
                        }
                    }
                    return null
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
                    if (!interacted && !finishing && webView === view) {
                        interacted = true
                        mute()
                        waitFor(0, System.currentTimeMillis() + options.maxWaitMs) { click(0) }
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (webView === view) fail("Обработчик страницы недоступен", rendererGone = true)
                    return true
                }
            }
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            callbacks.postDelayed({ finish() }, options.timeoutMs)
            callbacks.postDelayed(routeMonitor, ROUTE_CHECK_MS)
            callbacks.postDelayed(object : Runnable {
                override fun run() {
                    if (finishing) return
                    mute()
                    if (!finishing) callbacks.postDelayed(this, 1_000)
                }
            }, 1_000)
            val headers = options.headers.filterKeys { !it.equals("User-Agent", true) }
            val html = options.htmlContent
            if (html != null) {
                requests += "data:text/html;charset=utf-8,<html_content>"
                wv.loadDataWithBaseURL(url.ifBlank { null }, html, "text/html", "utf-8", null)
            } else {
                wv.loadUrl(url, headers)
            }
        }

        private fun mute() {
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            val wv = webView ?: return
            if (finishing) return
            runCatching {
                wv.evaluateJavascript(
                    "document.querySelectorAll('video,audio').forEach(function(m){m.muted=true;m.volume=0;})",
                    null,
                )
            }.onFailure { fail("Не удалось обработать WebView") }
        }

        private fun quote(s: String) = JsonPrimitive(s).toString()

        private fun waitFor(index: Int, deadline: Long, then: () -> Unit) {
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            val wv = webView ?: return
            if (finishing) return
            val selectors = options.waitForSelectors
            if (index >= selectors.size) return then()
            val sel = selectors[index]
            runCatching {
                wv.evaluateJavascript("!!document.querySelector(${quote(sel)})") { r ->
                    if (finishing || webView !== wv) return@evaluateJavascript
                    when {
                        r == "true" -> {
                            waitResults[sel] = true
                            waitFor(index + 1, deadline, then)
                        }
                        System.currentTimeMillis() >= deadline -> {
                            waitResults[sel] = false
                            waitFor(index + 1, deadline, then)
                        }
                        else -> callbacks.postDelayed({ waitFor(index, deadline, then) }, 300)
                    }
                }
            }.onFailure { fail("Не удалось обработать WebView") }
        }

        private fun click(index: Int) {
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            val wv = webView ?: return
            if (finishing || index >= options.clickSelectors.size) return
            val sel = options.clickSelectors[index]
            runCatching {
                wv.evaluateJavascript("(function(){var e=document.querySelector(${quote(sel)});if(!e)return false;e.click();return true})()") { r ->
                    if (finishing || webView !== wv) return@evaluateJavascript
                    if (r == "true") clicked += sel
                    callbacks.postDelayed({ click(index + 1) }, 250)
                }
            }.onFailure { fail("Не удалось обработать WebView") }
        }

        private fun finish() {
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            if (finishing) return
            finishing = true
            // Serialize with the interception callback before clearing its queued work.
            synchronized(requests) { callbacks.removeCallbacksAndMessages(null) }
            val wv = webView ?: return fail("WebView недоступен")
            if (!options.returnHtml) return complete(wv, null)
            callbacks.postDelayed(routeMonitor, ROUTE_CHECK_MS)
            callbacks.postDelayed({ complete(wv, null) }, HTML_GRACE_MS)
            runCatching {
                wv.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                    if (completed || webView !== wv) return@evaluateJavascript
                    val html = raw?.let { runCatching { Json.parseToJsonElement(it).jsonPrimitive.contentOrNull }.getOrNull() }
                    complete(wv, html)
                }
            }.onFailure { fail("Не удалось получить HTML") }
        }

        private fun complete(wv: WebView, html: String?) {
            if (completed || webView !== wv) return
            if (!routeAllowed()) return fail(SOURCE_WEBVIEW_ROUTE_ERROR)
            val result = runCatching { buildResult(wv, html) }.getOrElse { failure(url, "Не удалось получить результат WebView") }
            publish(result)
        }

        private fun buildResult(wv: WebView, html: String?): String {
            val finalUrl = wv.url ?: url
            val cookies = if (options.returnCookies) {
                CookieManager.getInstance().getCookie(finalUrl)?.split(';')?.mapNotNull { part ->
                    val i = part.indexOf('=')
                    if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
                }?.toMap()
            } else {
                null
            }
            val list = synchronized(requests) { requests.distinct() }
            return buildJsonObject {
                put("originalUrl", if (options.htmlContent != null) "data:text/html;charset=utf-8,<html_content>" else finalUrl)
                put("requests", JsonArray(list.map { JsonPrimitive(it) }))
                if (html != null) put("html", html)
                if (cookies != null) put("cookies", JsonObject(cookies.mapValues { JsonPrimitive(it.value) }))
                put("success", true)
                put("cutoffTriggered", cutoffUrl != null)
                cutoffUrl?.let { put("cutoffUrl", it) }
                put("htmlCaptured", html != null)
                put("cookiesCaptured", !cookies.isNullOrEmpty())
                put("elementsClicked", JsonArray(clicked.map { JsonPrimitive(it) }))
                put("waitResults", JsonObject(waitResults.mapValues { JsonPrimitive(it.value) }))
            }.toString()
        }

        fun fail(reason: String, rendererGone: Boolean = false) = publish(failure(url, reason), rendererGone)

        private fun publish(result: String, rendererGone: Boolean = false) {
            if (completed) return
            completed = true
            finishing = true
            synchronized(requests) { callbacks.removeCallbacksAndMessages(null) }
            val wv = webView
            webView = null
            if (wv != null) {
                // A dead renderer's WebView can only be destroyed, not stopped/navigated.
                if (!rendererGone) runCatching { wv.stopLoading() }
                runCatching { wv.destroy() }
            }
            runCatching { done(result) }.onFailure {
                Diag.w("Sora", "networkFetch: результат больше не принимается")
            }
        }
    }

    companion object {
        private const val HTML_GRACE_MS = 1_000L
        private const val ROUTE_CHECK_MS = 250L
        private const val MAX_ACTIVE = 3
        private const val MAX_REQUESTS = 2_000
    }
}
