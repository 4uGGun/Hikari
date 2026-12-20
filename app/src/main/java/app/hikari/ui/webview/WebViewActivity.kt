package app.hikari.ui.webview

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import app.hikari.container
import app.hikari.catalog.Shikimori
import app.hikari.net.SOURCE_WEBVIEW_UNSUPPORTED
import app.hikari.net.filteredTunnel
import java.io.ByteArrayInputStream
import app.hikari.sources.HikariSource
import app.hikari.sources.HikariWebSession
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.components.ScreenHeader
import app.hikari.ui.theme.HikariTheme
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import app.hikari.ui.theme.rememberIsDark

class WebViewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        val c = applicationContext.container
        val sourceId = intent.getLongExtra(EXTRA_SOURCE, -1L).takeIf { it != -1L }
        val title = intent.getStringExtra(EXTRA_TITLE)
        val scopedSource = sourceId?.takeUnless { it == Shikimori.SOURCE_ID }
        fun routeAllowed(): Boolean = scopedSource?.let(c.net::sourceWebViewAllowed) ?: true
        if (!routeAllowed()) {
            Toast.makeText(this, SOURCE_WEBVIEW_UNSUPPORTED, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val source = sourceId?.let(c.sources::get)
        val hikariLogin = intent.getBooleanExtra(EXTRA_HIKARI_LOGIN, false)
        val hikari = if (hikariLogin) {
            c.hikariSources.sources.value.firstOrNull { it.id == sourceId }
        } else {
            source as? HikariSource
        }
        val session = hikari?.webSession
        val isHikari = hikariLogin || hikari != null ||
            c.hikariSources.installed.value.any { it.manifest.sourceId == sourceId }
        if (isHikari && (hikari?.loginUrl != url || session == null)) {
            Toast.makeText(this, "Для входа в источник нужен WebView с поддержкой отдельных профилей.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val headers = (source as? AnimeHttpSource)
            ?.let { source -> runCatching { source.headers }.getOrNull() }
            ?.let { h -> h.names().associateWith { name -> h[name].orEmpty() } }
            .orEmpty()

        setContent {
            val settings by c.settings.state.collectAsStateWithLifecycle()
            val systemVpn by c.net.systemVpnActive.collectAsStateWithLifecycle()
            val permitted = (scopedSource == null || !settings.network.forSystemVpn(systemVpn).filteredTunnel) &&
                session?.isRouteAllowed() != false
            LaunchedEffect(permitted) {
                if (!permitted) {
                    Toast.makeText(this@WebViewActivity, SOURCE_WEBVIEW_UNSUPPORTED, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
            val dark = rememberIsDark(settings)
            DisposableEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            HikariTheme(settings) {
                if (permitted) WebViewScreen(url = url, headers = headers, title = title, session = session,
                    routeAllowed = { routeAllowed() && session?.isRouteAllowed() != false }, onClose = ::finish)
            }
        }
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_SOURCE = "source_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_HIKARI_LOGIN = "hikari_login"

        fun intent(context: Context, url: String, sourceId: Long?, title: String?): Intent =
            Intent(context, WebViewActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_SOURCE, sourceId ?: -1L)
                .putExtra(EXTRA_TITLE, title)

        internal fun hikariLoginIntent(context: Context, url: String, sourceId: Long, title: String): Intent =
            intent(context, url, sourceId, title).putExtra(EXTRA_HIKARI_LOGIN, true)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebViewScreen(
    url: String,
    headers: Map<String, String>,
    title: String?,
    session: HikariWebSession?,
    routeAllowed: () -> Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var loading by remember { mutableStateOf(true) }
    var pageTitle by remember { mutableStateOf(title) }
    var currentUrl by remember { mutableStateOf(url) }
    var canGoBack by remember { mutableStateOf(false) }
    var rendererGone by remember { mutableStateOf(false) }
    var viewGeneration by remember { mutableStateOf(0) }

    BackHandler(enabled = canGoBack) { webView?.goBack() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader(
            title = pageTitle?.takeIf { it.isNotBlank() } ?: "Браузер",
            subtitle = Uri.parse(currentUrl).host ?: currentUrl,
            onBack = { if (canGoBack) webView?.goBack() else onClose() },
        ) {
            GlassIconButton(Icons.Rounded.Refresh, "Обновить", {
                if (!routeAllowed()) {
                    onClose()
                } else if (rendererGone) {
                    rendererGone = false
                    loading = true
                    progress = 0f
                    viewGeneration++
                } else webView?.reload()
            }, size = 42.dp)
            if (session == null) GlassIconButton(Icons.Rounded.OpenInBrowser, "Открыть в браузере", {
                try {
                    if (!routeAllowed()) throw ActivityNotFoundException()
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "Нет приложения для открытия ссылки", Toast.LENGTH_SHORT).show()
                }
            }, size = 42.dp)
            GlassIconButton(Icons.Rounded.Close, "Закрыть", onClose, size = 42.dp)
        }
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            androidx.compose.animation.AnimatedVisibility(visible = loading, enter = fadeIn(), exit = fadeOut()) {
                ProgressLine(progress, Modifier.fillMaxWidth(), height = 3.dp, track = MaterialTheme.colorScheme.surfaceContainer)
            }
        }
        Box(Modifier.fillMaxSize()) {
            key(viewGeneration) {
                AndroidView(
                    modifier = Modifier.fillMaxSize().navigationBarsPadding().clip(MaterialTheme.shapes.extraSmall),
                    factory = { ctx ->
                        val host = FrameLayout(ctx)
                        if (!routeAllowed()) return@AndroidView host
                        WebView(ctx).apply {
                            if (session != null) WebViewCompat.setProfile(this, session.profileName)
                            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            if (session == null) {
                                setDefaultSettings()
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            } else {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                session.cookies.setAcceptThirdPartyCookies(this, false)
                            }
                            settings.setSupportMultipleWindows(false)
                            headers.entries.firstOrNull { it.key.equals("user-agent", ignoreCase = true) }?.let {
                                settings.userAgentString = it.value
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    if (webView !== view) return
                                    progress = newProgress / 100f
                                }

                                override fun onReceivedTitle(view: WebView, t: String?) {
                                    if (webView !== view) return
                                    if (!t.isNullOrBlank() && !t.startsWith("http")) pageTitle = t
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                    if (routeAllowed()) return null
                                    return WebResourceResponse("text/plain", "UTF-8", 403, "Route changed", emptyMap(),
                                        ByteArrayInputStream(ByteArray(0)))
                                }

                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    if (!routeAllowed()) return true
                                    if (session != null) return !session.allowsNavigation(request.url.toString())
                                    val scheme = request.url.scheme?.lowercase()
                                    if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data") return false
                                    // intent://, market:// and similar links are handed to the system.
                                    runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                                    return true
                                }

                                override fun onPageStarted(view: WebView, pageUrl: String?, favicon: Bitmap?) {
                                    if (webView !== view) return
                                    if (!routeAllowed()) {
                                        view.stopLoading()
                                        return
                                    }
                                    loading = true
                                    pageUrl?.let { currentUrl = it }
                                    canGoBack = view.canGoBack()
                                }

                                override fun onPageFinished(view: WebView, pageUrl: String?) {
                                    if (webView !== view) return
                                    loading = false
                                    pageUrl?.let { currentUrl = it }
                                    canGoBack = view.canGoBack()
                                    (session?.cookies ?: CookieManager.getInstance()).flush()
                                }

                                override fun doUpdateVisitedHistory(view: WebView, pageUrl: String?, isReload: Boolean) {
                                    if (webView === view) canGoBack = view.canGoBack()
                                }

                                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                    if (webView === view) {
                                        webView = null
                                        canGoBack = false
                                        loading = false
                                        rendererGone = true
                                    }
                                    // The FrameLayout, not Compose's AndroidView holder, owns this child.
                                    if (view.parent === host) {
                                        host.removeView(view)
                                        runCatching { view.destroy() }
                                    }
                                    return true
                                }
                            }
                            val extra = headers.filterKeys { !it.equals("user-agent", ignoreCase = true) }
                            webView = this
                            host.addView(this)
                            if (routeAllowed()) loadUrl(url, extra)
                        }
                        host
                    },
                    onRelease = { host ->
                        val view = host.getChildAt(0) as? WebView
                        if (view != null) {
                            if (webView === view) webView = null
                            host.removeView(view)
                            runCatching { view.stopLoading() }
                            runCatching { view.destroy() }
                        }
                    },
                )
            }
            if (rendererGone) {
                Text(
                    "Веб-страница перестала отвечать. Нажмите «Обновить».",
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }
}
