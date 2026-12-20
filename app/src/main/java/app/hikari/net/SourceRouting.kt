package app.hikari.net

import eu.kanade.tachiyomi.network.SourceBoundProxy
import eu.kanade.tachiyomi.network.SourceRouteAdmission
import eu.kanade.tachiyomi.network.SourceWebViewRoute
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/** null is app-level traffic, not a stand-in for an ambiguous source. */
internal fun NetSettings.allowsTunnelFor(sourceId: Long?): Boolean = when {
    sourceId == null || tunnelSourceMode == TunnelSourceMode.ALL -> true
    tunnelSourceMode == TunnelSourceMode.INCLUDE -> sourceId in tunnelSourceIds
    else -> sourceId !in tunnelSourceIds
}

internal fun NetSettings.forSourceRoute(sourceId: Long?): NetSettings =
    if (tunnelActive && !allowsTunnelFor(sourceId)) copy(tunnel = false) else this

internal val NetSettings.filteredTunnel: Boolean
    get() = tunnelActive && tunnelSourceMode != TunnelSourceMode.ALL

internal class SourceTunnelUnavailable : IOException("Туннель для этого источника не запущен.")
internal class SourceRouteChanged : InterruptedIOException("Маршрут источника изменился. Повторите запрос.")
internal class SourceNetworkUnsupported(message: String) : InterruptedIOException(message)
internal const val SOURCE_WEBVIEW_UNSUPPORTED = "При фильтрации туннеля браузер источника недоступен: Android использует общий маршрут WebView."
internal const val SOURCE_TORRENT_UNSUPPORTED = "При фильтрации туннеля торренты источников недоступны: у TorrServer один общий маршрут."

/**
 * Routing identity is the installed source ID, not its URL, CDN, headers, or current thread.
 * Each bound client has its own pool and a single immutable route per HTTP call. Keep the
 * source's own authentication/cookies, but do not share cached bytes or connections between
 * route identities. A source change while a call/redirect is in progress stops the call.
 */
internal class SourceRouteBinding(
    private val settings: () -> NetSettings,
    private val tunnelPort: () -> Int?,
    private val sourceId: Long?,
    private val waitForTunnelPort: () -> Int? = tunnelPort,
) {
    private val generation = AtomicLong()
    private val active = WeakHashMap<Call, Long>()
    private val clients = WeakHashMap<OkHttpClient, Unit>()

    private data class Plan(val settings: NetSettings, val tunnelPort: Int?, val epoch: Long, val filtered: Boolean) {
        fun proxy(host: String?) = AppProxySelector.routeProxy(host, settings, tunnelPort,
            bypassLocal = !filtered || !settings.tunnelActive)

        fun checkHost(host: String?): String {
            val present = host ?: throw SourceNetworkUnsupported("Некорректный адрес источника.")
            if (filtered && settings.tunnelActive && AppProxySelector.isLocal(present))
                throw SourceNetworkUnsupported("Локальный адрес недоступен по туннелю источника.")
            return present
        }

    }

    private fun plan(): Plan {
        val epoch = generation.get()
        val saved = settings()
        val selected = saved.forSourceRoute(sourceId)
        val port = if (selected.tunnelActive) tunnelPort() ?: waitForTunnelPort() ?: throw SourceTunnelUnavailable() else null
        return Plan(selected, port, epoch, sourceId != null && saved.filteredTunnel)
    }

    private fun verify(plan: Plan) {
        val now = settings()
        if (generation.get() != plan.epoch || now.forSourceRoute(sourceId) != plan.settings ||
            plan.filtered != (sourceId != null && now.filteredTunnel) ||
            plan.settings.tunnelActive && tunnelPort() != plan.tunnelPort)
            throw SourceRouteChanged()
    }

    fun bind(base: OkHttpClient): OkHttpClient {
        // OkHttp selects an initial/redirect route synchronously on the call's execution thread.
        // Set the value only while that same call is executing; no mutable global proxy switch.
        // If a builder extension dispatches a nested call onto another thread, it gets its own
        // admitted plan. Unscoped selector calls fail closed rather than defaulting to DIRECT.
        val current = ThreadLocal<Plan>()
        val running = ThreadLocal<Call>()

        fun <T> onAdmitted(block: (Plan) -> T): T {
            val p = current.get() ?: throw SourceRouteChanged()
            return try {
                verify(p)
                block(p)
            } catch (e: InterruptedIOException) {
                // OkHttp's fast-fallback route planner can otherwise keep asking for routes
                // after proxy/DNS selection rejected an obsolete plan.
                running.get()?.cancel()
                throw e
            }
        }

        val selector = object : ProxySelector(), SourceBoundProxy {
            override val boundSourceId: Long get() = sourceId ?: Long.MIN_VALUE

            override fun select(uri: URI?): List<Proxy> = onAdmitted { p ->
                listOf(p.proxy(p.checkHost(uri?.host)))
            }
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        }
        val auth = AppProxyAuthenticator { current.get()?.settings ?: settings().forSourceRoute(sourceId) }
        val admit = Interceptor { chain ->
            val p = plan()
            verify(p)
            // OkHttp can skip ProxySelector entirely for a URL accepted by its parser
            // but without a java.net.URI host, falling back to DIRECT.
            p.checkHost(chain.request().url.toUri().host)
            val call = chain.call()
            synchronized(active) {
                verify(p)
                active[call] = p.epoch
            }
            val previous = current.get()
            val previousCall = running.get()
            current.set(p)
            running.set(call)
            try {
                val request = chain.request().newBuilder()
                    .apply { sourceId?.let { tag(SourceRouteAdmission::class.java, SourceRouteAdmission(it)) } }
                    .tag(SourceWebViewRoute::class.java, SourceWebViewRoute {
                        sourceId == null || !settings().filteredTunnel
                    }).build()
                val response = chain.proceed(request)
                val body = response.body
                val guarded = object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        try {
                            verify(p)
                            return super.read(sink, byteCount).also { if (it < 0L) forget(call) }
                        } catch (e: IOException) {
                            forget(call)
                            call.cancel()
                            throw e
                        }
                    }

                    override fun close() {
                        try { super.close() } finally { forget(call) }
                    }
                }.buffer()
                response.newBuilder().body(guarded.asResponseBody(body.contentType(), body.contentLength())).build()
            } catch (e: Throwable) {
                forget(call)
                if (e is SourceRouteChanged || e is SourceNetworkUnsupported) call.cancel()
                throw e
            } finally {
                if (previous == null) current.remove() else current.set(previous)
                if (previousCall == null) running.remove() else running.set(previousCall)
            }
        }
        val routeGuard = Interceptor { chain ->
            val request = chain.request()
            val p = onAdmitted { plan ->
                val host = plan.checkHost(request.url.toUri().host)
                if (chain.connection()?.route()?.proxy != plan.proxy(host)) throw SourceRouteChanged()
                plan
            }
            val response = chain.proceed(request)
            try {
                // Refuse a stale 3xx before OkHttp can use it to start a new exchange.
                verify(p)
                response
            } catch (e: SourceRouteChanged) {
                response.close()
                chain.call().cancel()
                throw e
            }
        }
        return base.newBuilder()
            .proxy(null)
            .proxySelector(selector)
            .proxyAuthenticator(auth)
            .dns { host ->
                onAdmitted { p ->
                    // AWG is SOCKS with a literal loopback address: the destination name is
                    // resolved by the tunnel. If OkHttp tries local DNS on a redirect, stop.
                    if (p.settings.tunnelActive && (p.filtered || !AppProxySelector.isLocal(host)))
                        throw SourceNetworkUnsupported("Источник не может перейти на прямое DNS-разрешение.")
                    base.dns.lookup(host)
                }
            }
            .connectionPool(ConnectionPool())
            .dispatcher(Dispatcher().apply {
                maxRequests = base.dispatcher.maxRequests
                maxRequestsPerHost = base.dispatcher.maxRequestsPerHost
            })
            .cache(null)
            .apply {
                interceptors().add(0, admit)
                networkInterceptors().add(0, routeGuard)
            }
            .build().also { synchronized(clients) { clients[it] = Unit } }
    }

    private fun forget(call: Call) = synchronized(active) { active.remove(call) }

    fun invalidate() {
        val epoch = generation.incrementAndGet()
        val stale = synchronized(active) { active.entries.filter { it.value < epoch }.map { it.key } }
        stale.forEach(Call::cancel)
        val bound = synchronized(clients) { clients.keys.toList() }
        bound.forEach { it.connectionPool.evictAll() }
    }
}
