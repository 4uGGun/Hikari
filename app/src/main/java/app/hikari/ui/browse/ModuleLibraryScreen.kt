package app.hikari.ui.browse

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.hikari.container
import app.hikari.sora.SoraLinks
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.components.ScreenHeader
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import kotlinx.coroutines.launch

/**
 * A Sora module library (the page from sora://default_page?url=…). Its «add» buttons are sora://, luna:// or
 * shirox:// module links — they open the add dialog instead of leaving the app.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ModuleLibraryScreen(url: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.container
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var loading by remember { mutableStateOf(true) }
    var pageTitle by remember { mutableStateOf<String?>(null) }
    var currentUrl by remember { mutableStateOf(url) }
    var canGoBack by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = canGoBack) { webView?.goBack() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenHeader(
            title = pageTitle?.takeIf { it.isNotBlank() } ?: "Каталог модулей",
            subtitle = Uri.parse(currentUrl).host ?: currentUrl,
            onBack = onBack,
        ) {
            GlassIconButton(Icons.Rounded.Refresh, "Обновить", { webView?.reload() }, size = 42.dp)
            GlassIconButton(Icons.Rounded.OpenInBrowser, "Открыть в браузере", {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))) }
            }, size = 42.dp)
        }
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            androidx.compose.animation.AnimatedVisibility(visible = loading, enter = fadeIn(), exit = fadeOut()) {
                ProgressLine(progress, Modifier.fillMaxWidth(), height = 3.dp, track = MaterialTheme.colorScheme.surfaceContainer)
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setDefaultSettings()
                    settings.setSupportMultipleWindows(false)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                            progress = newProgress / 100f
                        }

                        override fun onReceivedTitle(view: WebView, t: String?) {
                            if (!t.isNullOrBlank() && !t.startsWith("http")) pageTitle = t
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val target = request.url.toString()
                            when (val link = SoraLinks.parse(target)) {
                                is SoraLinks.Module -> {
                                    pending = link.url
                                    return true
                                }
                                is SoraLinks.Library -> {
                                    c.settings.setModuleLibraryUrl(link.url)
                                    view.loadUrl(link.url)
                                    return true
                                }
                                null -> Unit
                            }
                            if (SoraLinks.isAppLink(target)) {
                                scope.launch { snackbar.showSnackbar("Эта ссылка не поддерживается") }
                                return true
                            }
                            val scheme = request.url.scheme?.lowercase()
                            if (scheme == "http" || scheme == "https") {
                                // A direct link to a manifest: offer to add it rather than show raw JSON.
                                if (request.url.path?.endsWith(".json", ignoreCase = true) == true) {
                                    pending = target
                                    return true
                                }
                                return false
                            }
                            if (scheme == "about" || scheme == "data" || scheme == "blob") return false
                            runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                            return true
                        }

                        override fun onPageStarted(view: WebView, pageUrl: String?, favicon: Bitmap?) {
                            loading = true
                            pageUrl?.let { currentUrl = it }
                            canGoBack = view.canGoBack()
                        }

                        override fun onPageFinished(view: WebView, pageUrl: String?) {
                            loading = false
                            pageUrl?.let { currentUrl = it }
                            canGoBack = view.canGoBack()
                            CookieManager.getInstance().flush()
                        }

                        override fun doUpdateVisitedHistory(view: WebView, pageUrl: String?, isReload: Boolean) {
                            canGoBack = view.canGoBack()
                        }
                    }
                    loadUrl(url)
                    webView = this
                }
            },
            onRelease = { view ->
                view.stopLoading()
                view.destroy()
            },
        )
    }

    pending?.let { moduleUrl ->
        ModuleInstallDialog(
            url = moduleUrl,
            onDismiss = { pending = null },
            onAdded = { m ->
                pending = null
                scope.launch { snackbar.showSnackbar("Модуль «${m.manifest.sourceName}» добавлен") }
            },
        )
    }
}
