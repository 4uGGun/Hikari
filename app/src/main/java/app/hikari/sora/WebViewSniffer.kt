package app.hikari.sora

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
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
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** `networkFetch` for Sora modules: opens the page in an invisible WebView and records every request it makes. */
class WebViewSniffer(private val context: Context) : SoraBrowser {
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

    override fun sniff(url: String, optionsJson: String, done: (resultJson: String) -> Unit) {
        val options = parse(optionsJson)
        if (active.incrementAndGet() > MAX_ACTIVE) {
            active.decrementAndGet()
            done(failure(url, "Слишком много одновременных networkFetch"))
            return
        }
        main.post {
            runCatching { Session(url, options) { result -> active.decrementAndGet(); done(result) }.start() }.onFailure {
                active.decrementAndGet()
                Diag.w("Sora", "networkFetch: WebView недоступен", it)
                done(failure(url, "WebView недоступен: ${it.message}"))
            }
        }
    }

    private fun failure(url: String, error: String) = buildJsonObject {
        put("originalUrl", url)
        put("requests", JsonArray(emptyList()))
        put("success", false)
        put("error", error)
    }.toString()

    private inner class Session(val url: String, val options: Options, val done: (String) -> Unit) {
        private val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val clicked = mutableListOf<String>()
        private val waitResults = linkedMapOf<String, Boolean>()
        private var webView: WebView? = null
        private var finished = false
        private var interacted = false
        @Volatile private var cutoffUrl: String? = null

        @SuppressLint("SetJavaScriptEnabled")
        fun start() {
            val wv = WebView(context)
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
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url.toString()
                    if (requests.size < MAX_REQUESTS) requests += u
                    val cut = options.cutoff
                    if (cut != null && cutoffUrl == null && u.contains(cut)) {
                        cutoffUrl = u
                        main.post { finish() }
                    }
                    return null
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (!interacted && !finished) {
                        interacted = true
                        mute()
                        waitFor(0, System.currentTimeMillis() + options.maxWaitMs) { click(0) }
                    }
                }
            }
            main.postDelayed({ finish() }, options.timeoutMs)
            main.postDelayed(object : Runnable {
                override fun run() {
                    if (finished) return
                    mute()
                    main.postDelayed(this, 1_000)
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
            webView?.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(m){m.muted=true;m.volume=0;})",
                null,
            )
        }

        private fun quote(s: String) = JsonPrimitive(s).toString()

        private fun waitFor(index: Int, deadline: Long, then: () -> Unit) {
            val wv = webView ?: return
            if (finished) return
            val selectors = options.waitForSelectors
            if (index >= selectors.size) return then()
            val sel = selectors[index]
            wv.evaluateJavascript("!!document.querySelector(${quote(sel)})") { r ->
                when {
                    r == "true" -> {
                        waitResults[sel] = true
                        waitFor(index + 1, deadline, then)
                    }
                    System.currentTimeMillis() >= deadline -> {
                        waitResults[sel] = false
                        waitFor(index + 1, deadline, then)
                    }
                    else -> main.postDelayed({ waitFor(index, deadline, then) }, 300)
                }
            }
        }

        private fun click(index: Int) {
            val wv = webView ?: return
            if (finished || index >= options.clickSelectors.size) return
            val sel = options.clickSelectors[index]
            wv.evaluateJavascript("(function(){var e=document.querySelector(${quote(sel)});if(!e)return false;e.click();return true})()") { r ->
                if (r == "true") clicked += sel
                main.postDelayed({ click(index + 1) }, 250)
            }
        }

        private fun finish() {
            if (finished) return
            finished = true
            val wv = webView
            if (wv == null) {
                done(failure(url, "WebView недоступен"))
                return
            }
            if (options.returnHtml) {
                wv.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                    val html = runCatching { Json.parseToJsonElement(raw).jsonPrimitive.contentOrNull }.getOrNull()
                    complete(wv, html)
                }
            } else {
                complete(wv, null)
            }
        }

        private fun complete(wv: WebView, html: String?) {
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
            val result = buildJsonObject {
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
            webView = null
            runCatching {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
            done(result)
        }
    }

    companion object {
        private const val MAX_ACTIVE = 3
        private const val MAX_REQUESTS = 2_000
    }
}
