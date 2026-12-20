package app.hikari.sources

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/** Runs managed browser checks in the package's isolated profile; does not automate interactive CAPTCHA input. */
internal class HikariCloudflareSolver(
    private val context: Context,
    private val sessions: HikariSessions,
    private val webUserAgent: () -> String?,
) {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun solve(url: HttpUrl): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!sessions.isWebViewAllowed()) return@withContext false
        val session = sessions.open(url) ?: return@withContext false
        if (!session.allowsNavigation(url.toString())) return@withContext false
        val userAgent = webUserAgent()?.takeIf { it.isNotBlank() } ?: return@withContext false
        // WebKit 1.14 has origin-scoped messaging, but not Mihon's newer execution-world APIs.
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return@withContext false
        val atDocumentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        val previous = session.clearanceFingerprint(url)
        if (!session.removeClearance(url)) return@withContext false
        val origin = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/")
        val origins = setOf(origin)
        val handler = Handler(Looper.getMainLooper())
        val web = WebView(context)
        var poll: Runnable? = null
        var listenerScript: ScriptHandler? = null
        var listenerAdded = false
        var rendererGone = false
        var passed = false
        try {
            WebViewCompat.setProfile(web, session.profileName)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                userAgentString = userAgent
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
            }
            session.cookies.setAcceptThirdPartyCookies(web, false)
            suspendCancellableCoroutine { continuation ->
                var loaded = false
                var documentHttpError = false
                var documentChallengeHeader = false
                var challengeFound = false
                var challengeFailed = false
                var generation = 0
                var documentUrl: HttpUrl? = null
                fun documentAddress(value: String?): HttpUrl? =
                    value?.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()
                fun finish(success: Boolean) {
                    if (continuation.isActive) {
                        passed = success
                        continuation.resume(success)
                    }
                }
                WebViewCompat.addWebMessageListener(web, MESSAGE_OBJECT, origins) { _, message, sourceOrigin, isMainFrame, _ ->
                    if (continuation.isActive && !rendererGone && isMainFrame &&
                        sourceOrigin.scheme == "https" && sourceOrigin.host == session.host &&
                        (sourceOrigin.port == -1 || sourceOrigin.port == 443) &&
                        message.type == WebMessageCompat.TYPE_STRING
                    ) {
                        when (message.data) {
                            // This bridge is page-visible, so events can only abort, never grant clearance.
                            "interactiveBegin", "fail" -> {
                                challengeFailed = true
                                finish(false)
                            }
                        }
                    }
                }
                listenerAdded = true
                if (atDocumentStart) {
                    listenerScript = WebViewCompat.addDocumentStartJavaScript(web, CHALLENGE_LISTENER, origins)
                }
                web.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val blocked = !session.allowsNavigation(request.url.toString())
                        if (blocked && request.isForMainFrame) finish(false)
                        return blocked
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val resource = request.url.toString().toHttpUrlOrNull()
                        val permitted = session.isRouteAllowed() && resource != null && resource.isHttps && resource.port == 443 &&
                            resource.username.isEmpty() && resource.password.isEmpty() &&
                            (resource.host == session.host || resource.host == "challenges.cloudflare.com")
                        val public = permitted && runCatching {
                            Dns.SYSTEM.lookup(resource.host).let { addresses ->
                                addresses.isNotEmpty() && addresses.all(HikariNetwork::isPublic)
                            }
                        }.getOrDefault(false)
                        return if (public) null else WebResourceResponse(
                            "text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)),
                        )
                    }

                    override fun onPageStarted(view: WebView, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                        if (!continuation.isActive || rendererGone) return
                        generation++
                        loaded = false
                        documentHttpError = false
                        documentChallengeHeader = false
                        documentUrl = documentAddress(pageUrl)
                        if (pageUrl == null || !session.allowsNavigation(pageUrl)) {
                            view.stopLoading()
                            finish(false)
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse,
                    ) {
                        if (!continuation.isActive || rendererGone || !request.isForMainFrame ||
                            documentAddress(request.url.toString()) != documentUrl
                        ) return
                        documentHttpError = true
                        documentChallengeHeader = errorResponse.responseHeaders.orEmpty().any { (name, value) ->
                            name.equals("cf-mitigated", true) && value.equals("challenge", true)
                        }
                        if (documentChallengeHeader) challengeFound = true
                        // A legacy challenge can lack cf-mitigated; inspect its DOM before aborting.
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) finish(false)
                    }

                    override fun onPageFinished(view: WebView, pageUrl: String?) {
                        if (!continuation.isActive || rendererGone || pageUrl == null ||
                            !session.allowsNavigation(pageUrl) || documentAddress(pageUrl) != documentUrl ||
                            documentAddress(view.url) != documentUrl
                        ) return
                        loaded = true
                        // On older providers this can miss events fired before onPageFinished.
                        if (!atDocumentStart) view.evaluateJavascript(CHALLENGE_LISTENER, null)
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        rendererGone = true
                        finish(false)
                        // Returning false here would terminate the app, not just fail the check.
                        return true
                    }
                }
                poll = object : Runnable {
                    override fun run() {
                        if (!continuation.isActive || rendererGone || challengeFailed) return
                        if (!session.isRouteAllowed()) return finish(false)
                        if (loaded) {
                            val pageGeneration = generation
                            web.evaluateJavascript(PAGE_IS_CHALLENGE) { result ->
                                if (!continuation.isActive || rendererGone || challengeFailed || !loaded ||
                                    generation != pageGeneration
                                ) return@evaluateJavascript
                                if (!session.isRouteAllowed()) return@evaluateJavascript finish(false)
                                when (result) {
                                    "true" -> challengeFound = true
                                    "false" -> {
                                        if (documentChallengeHeader) return@evaluateJavascript
                                        if (documentHttpError) {
                                            finish(false)
                                        } else if (hasFreshClearance(previous, session.clearanceFingerprint(url))) {
                                            session.cookies.flush()
                                            finish(true)
                                        } else if (!challengeFound) {
                                            // The first browser document was neither a challenge nor a fresh clearance.
                                            finish(false)
                                        }
                                    }
                                }
                            }
                        }
                        if (continuation.isActive) handler.postDelayed(this, 500L)
                    }
                }
                if (session.isRouteAllowed()) {
                    handler.post(poll!!)
                    web.loadUrl(url.toString())
                } else finish(false)
            }
        } finally {
            // The caller's timeout/cancellation must still clean up on the main thread.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                poll?.let(handler::removeCallbacks)
                try {
                    if (!rendererGone) {
                        if (listenerAdded) WebViewCompat.removeWebMessageListener(web, MESSAGE_OBJECT)
                        listenerScript?.remove()
                        web.stopLoading()
                    }
                } finally {
                    // Once its renderer is gone, destroy is the only legal WebView operation.
                    try {
                        web.destroy()
                    } finally {
                        if (!passed) session.removeClearance(url)
                    }
                }
            }
        }
    }

    companion object {
        internal fun hasFreshClearance(previous: String?, current: String?): Boolean =
            !current.isNullOrBlank() && current != previous

        private const val MESSAGE_OBJECT = "hikariCloudflare"

        private val CHALLENGE_LISTENER = """
            (function () {
                if (window.top !== window || window.__hikariCloudflareListener) return;
                window.__hikariCloudflareListener = true;
                window.addEventListener("message", function (message) {
                    var data = message.data;
                    if (!data || data.source !== "cloudflare-challenge") return;
                    if (data.event === "interactiveBegin" || data.event === "fail") {
                        var bridge = window.hikariCloudflare;
                        if (bridge && typeof bridge.postMessage === "function") bridge.postMessage(data.event);
                    }
                });
            })();
        """.trimIndent()

        private const val PAGE_IS_CHALLENGE =
            "(function(){return typeof window._cf_chl_opt !== 'undefined' || " +
                "document.querySelector('#challenge-running,#challenge-stage,#challenge-error-title,#challenge-error-text') !== null;})()"
    }
}