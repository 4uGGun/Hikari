package app.hikari.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.Closeable
import java.io.IOException

/**
 * Request-level browser checks, adapted from Mihon to isolated source profiles.
 * The enqueue callback receives the retried response; no JS invocation tags or handler retries are needed.
 */
internal class HikariCloudflareBypass(
    private val enabled: () -> Boolean,
    private val webUserAgent: () -> String?,
    private val report: (String) -> Unit,
    scope: CoroutineScope,
    private val solver: suspend (HttpUrl) -> Boolean,
) : Interceptor, Closeable {
    private val job = SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
    private val solveScope = CoroutineScope(scope.coroutineContext + job + Dispatchers.Default)
    private val lock = Any()
    private val hosts = mutableMapOf<String, Host>()

    private class Host {
        var generation = 0L
        var solve: Solve? = null
    }

    private class Solve(val task: Deferred<Boolean>) {
        var consumers = 0
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = synchronized(lock) { hosts.getOrPut(request.url.host) { Host() } }
        // Requests arriving during a browser check wait before sending rejected cookies again.
        val active = synchronized(lock) {
            host.solve?.takeIf { !it.task.isCompleted }?.also { it.consumers++ }
        }
        if (active != null) {
            try {
                await(chain, active)
            } finally {
                release(active)
            }
        }
        val generation = synchronized(lock) { host.generation }
        val response = chain.proceed(request)
        if (!enabled() || !job.isActive || !isChallenge(response)) return response
        // A one-shot or duplex upload must never be silently replayed.
        if (request.body?.let { it.isOneShot() || it.isDuplex() } == true) return response
        val userAgent = webUserAgent()?.takeIf { it.isNotBlank() } ?: return response
        try {
            val solve = synchronized(lock) {
                ensureActive(chain)
                // In-flight requests share the outcome, including a failed check.
                val existing = host.solve?.takeUnless {
                    it.task.isCancelled || it.task.isCompleted && host.generation == generation
                }
                val browserUrl = if (request.method == "GET") response.request.url else {
                    response.request.url.newBuilder().encodedPath("/").query(null).fragment(null).build()
                }
                val selected = existing ?: newSolve(browserUrl).also {
                    host.generation++
                    host.solve = it
                }
                selected.consumers++
                selected
            }
            val passed = try {
                await(chain, solve)
            } finally {
                release(solve)
            }
            if (!passed) return response
            response.close()
            // Use the application request, not response.request with its rejected Cookie header.
            // OkHttp's BridgeInterceptor reapplies the profile's cookies on this exchange.
            val retried = chain.proceed(request.newBuilder().header("User-Agent", userAgent).build())
            if (isChallenge(retried)) {
                report("${request.url.host}: HTTP-повтор снова получил проверку Cloudflare")
            }
            return retried
        } catch (e: Exception) {
            response.close()
            if (e is IOException) throw e
            throw IOException("Не удалось выполнить браузерную проверку источника", e)
        }
    }

    private fun ensureActive(chain: Interceptor.Chain) {
        if (chain.call().isCanceled() || !job.isActive || !enabled()) {
            throw IOException("Проверка источника отменена")
        }
    }

    private fun await(chain: Interceptor.Chain, solve: Solve): Boolean = runBlocking {
        solve.task.start()
        while (!solve.task.isCompleted) {
            ensureActive(chain)
            delay(50)
        }
        ensureActive(chain)
        solve.task.await()
    }

    private fun release(solve: Solve) {
        synchronized(lock) {
            solve.consumers--
            if (solve.consumers == 0 && !solve.task.isCompleted) solve.task.cancel()
        }
    }

    private fun newSolve(url: HttpUrl): Solve = Solve(solveScope.async(start = CoroutineStart.LAZY) {
        try {
            report("${url.host}: начата браузерная проверка Cloudflare")
            val passed = withTimeoutOrNull(SOLVE_TIMEOUT_MS) { solver(url) } == true
            report(
                if (passed) "${url.host}: проверка Cloudflare пройдена в WebView"
                else "${url.host}: автоматическая проверка Cloudflare не пройдена; доступен вход через WebView",
            )
            passed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            report("${url.host}: ошибка автоматической проверки Cloudflare")
            false
        }
    })

    override fun close() {
        job.cancel()
        synchronized(lock) { hosts.clear() }
    }

    companion object {
        internal const val SOLVE_TIMEOUT_MS = 30_000L
        private const val PEEK_BYTES = 512L * 1024

        internal fun isChallenge(response: Response): Boolean {
            if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) return true
            if (response.code != 403 && response.code != 503) return false
            if (response.header("Server")?.startsWith("cloudflare", ignoreCase = true) != true) return false
            val body = runCatching { response.peekBody(PEEK_BYTES).string() }.getOrNull() ?: return false
            return "/cdn-cgi/challenge-platform/" in body || "challenge-error-title" in body
        }
    }
}