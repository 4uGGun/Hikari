package app.hikari.sora

import app.hikari.util.Diag
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.JSFunction
import com.whl.quickjs.wrapper.QuickJSContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** An error thrown by the module's script (its message is shown to the user). */
class SoraScriptException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Both redirect policies inherit the parent transport and its source identity, if bound. */
class SoraHttp(base: OkHttpClient, callTimeoutSeconds: Long = 30) {
    val client: OkHttpClient = base.newBuilder()
        .cache(null)
        .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
        .build()
    val noRedirects: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    }
}

/** Loads pages in an invisible browser and reports the requests they make (Sora's `networkFetch`). */
fun interface SoraBrowser {
    fun sniff(url: String, optionsJson: String, done: (resultJson: String) -> Unit)

    fun sniffWhenPermitted(url: String, optionsJson: String, permitted: () -> Boolean, done: (String) -> Unit) {
        if (!soraBrowserPermitted(permitted)) return done(soraBrowserFailure(url, SOURCE_WEBVIEW_ROUTE_ERROR))
        sniff(url, optionsJson) { result ->
            done(if (soraBrowserPermitted(permitted)) result else soraBrowserFailure(url, SOURCE_WEBVIEW_ROUTE_ERROR))
        }
    }
}

internal const val SOURCE_WEBVIEW_ROUTE_ERROR =
    "networkFetch недоступен для текущего маршрута. Измените режим туннеля в настройках сети."

internal fun soraBrowserPermitted(permitted: () -> Boolean): Boolean =
    try { permitted() } catch (_: Exception) { false }

internal fun soraBrowserFailure(url: String, error: String): String = buildJsonObject {
    put("originalUrl", url)
    put("requests", JsonArray(emptyList()))
    put("success", false)
    put("error", error)
}.toString()

/**
 * Runs one module's script in its own QuickJS context. The context lives on a dedicated thread (QuickJS is
 * single-threaded), is created on first use and closed after a few idle minutes.
 */
class SoraRuntime(
    private val name: String,
    private val script: () -> String,
    private val http: SoraHttp,
    private val browser: SoraBrowser? = null,
    private val sourceBootstrap: String? = null,
    private val browserRouteAllowed: () -> Boolean = { true },
) : Closeable {

    private val pending = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val seq = AtomicLong()
    private var engine: Engine? = null
    @Volatile private var lastUsed = 0L
    @Volatile private var closed = false

    private class Box(val value: String?)

    /** Calls a global function of the module. Arguments are strings; the result is JSON text (or null). */
    suspend fun call(function: String, args: List<String>, timeoutMs: Long): String? {
        check(!closed) { "Модуль «$name» выключен" }
        val id = seq.incrementAndGet().toString()
        val result = CompletableDeferred<String?>()
        pending[id] = result
        val e = engine()
        try {
            e.post(onError = { t -> result.completeExceptionally(t.asScriptError()) }) {
                e.ensureContext()
                e.invoke!!.callVoid(id, function, JsonArray(args.map { JsonPrimitive(it) }).toString())
            }
            val box = withTimeoutOrNull(timeoutMs) { Box(result.await()) }
            if (box == null) {
                if (sourceBootstrap == null) e.abandonIfStuck()
                throw SoraScriptException("Модуль «$name» не ответил за ${timeoutMs / 1000} с ($function)")
            }
            return box.value
        } finally {
            pending.remove(id)
            lastUsed = now()
            e.scheduleIdleClose()
        }
    }

    override fun close() {
        closed = true
        val e = synchronized(this) { engine.also { engine = null } }
        e?.shutdown()
        pending.values.forEach { it.completeExceptionally(SoraScriptException("Модуль «$name» выключен")) }
    }

    private fun engine(): Engine = synchronized(this) { engine ?: Engine().also { engine = it } }

    private fun Throwable.asScriptError(): Throwable = when (this) {
        is SoraScriptException -> this
        is RejectedExecutionException -> SoraScriptException("Модуль «$name» был перезапущен, повторите попытку", this)
        else -> SoraScriptException("Модуль «$name»: ${message ?: javaClass.simpleName}", this)
    }

    private inner class Engine {
        /** The engine thread: kept to lower its priority if a script hangs in it (see [abandonIfStuck]). */
        @Volatile var worker: Thread? = null
        val executor = ScheduledThreadPoolExecutor(1) { r ->
            Thread(null, r, "sora-${name.take(24)}", THREAD_STACK).apply { isDaemon = true }.also { worker = it }
        }.apply {
            executeExistingDelayedTasksAfterShutdownPolicy = false
            continueExistingPeriodicTasksAfterShutdownPolicy = false
            removeOnCancelPolicy = true
        }
        var ctx: QuickJSContext? = null
        var invoke: JSFunction? = null
        var fetchDone: JSFunction? = null
        var timerFire: JSFunction? = null
        @Volatile var busySince = 0L
        @Volatile var dead = false
        val calls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
        val logLines = AtomicInteger()
        var idleTask: ScheduledFuture<*>? = null

        fun post(onError: (Throwable) -> Unit = { logError(it) }, block: () -> Unit) {
            if (dead) return onError(RejectedExecutionException("closed"))
            try {
                executor.execute { exec(onError, block) }
            } catch (t: RejectedExecutionException) {
                onError(t)
            }
        }

        fun postDelayed(ms: Long, block: () -> Unit) {
            if (dead) return
            try {
                executor.schedule(Runnable { exec({ logError(it) }, block) }, ms, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
            }
        }

        private fun exec(onError: (Throwable) -> Unit, block: () -> Unit) {
            if (dead) return onError(RejectedExecutionException("closed"))
            busySince = now()
            try {
                block()
            } catch (t: Throwable) {
                onError(t)
            } finally {
                busySince = 0L
            }
        }

        private fun logError(t: Throwable) {
            if (t !is RejectedExecutionException) Diag.w(TAG, "$name: ${t.message}", t)
        }

        fun ensureContext() {
            if (ctx != null) return
            ensureNative()
            val c = QuickJSContext.create()
            try {
                c.setMemoryLimit(memoryLimit)
                c.setMaxStackSize(JS_STACK)
                val g = c.globalObject
                g.setProperty("__hk_log", JSCallFunction { a -> onLog(a.str(0), a.str(1)); null })
                g.setProperty("__hk_done", JSCallFunction { a -> onDone(a.str(0), a.str(1) == "1", a.getOrNull(2)?.toString()); null })
                g.setProperty("__hk_fetch", JSCallFunction { a -> onFetch(a.str(0), a.str(1)); null })
                g.setProperty("__hk_sniff", JSCallFunction { a -> onSniff(a.str(0), a.str(1), a.str(2)); null })
                g.setProperty("__hk_timer", JSCallFunction { a -> onTimer(a.str(0), a.str(1).toLongOrNull() ?: 0L); null })
                g.setProperty("__hk_b64", JSCallFunction { a -> base64(a.str(0), a.str(1)) })
                c.evaluate(sourceBootstrap ?: BOOTSTRAP, if (sourceBootstrap == null) "hikari-sora.js" else "hikari-sources.js")
                c.evaluate(script(), "${name.replace(Regex("[^\\w.-]"), "_")}.js")
                invoke = g.getJSFunction("__hk_invoke")
                fetchDone = g.getJSFunction("__hk_fetch_done")
                if (sourceBootstrap == null) timerFire = g.getJSFunction("__hk_timer_fire")
                ctx = c
                Diag.i(TAG, "$name: скрипт загружен")
            } catch (t: Throwable) {
                runCatching { c.destroy() }
                throw SoraScriptException("Скрипт модуля «$name» не запустился: ${t.message ?: t.javaClass.simpleName}", t)
            }
        }

        private fun onLog(level: String, message: String) {
            val n = logLines.incrementAndGet()
            when {
                n < MAX_LOG_LINES -> {
                    val text = "$name: ${message.take(MAX_LOG_CHARS)}"
                    if (level == "error" || level == "warn") Diag.w(TAG, text) else Diag.i(TAG, text)
                }
                n == MAX_LOG_LINES -> Diag.i(TAG, "$name: дальнейшие сообщения модуля скрыты")
            }
        }

        private fun onDone(id: String, ok: Boolean, payload: String?) {
            val d = pending[id] ?: return
            if (ok) d.complete(payload) else d.completeExceptionally(SoraScriptException(cleanError(payload)))
        }

        private fun reply(id: String, ok: Boolean, payload: String) = post {
            fetchDone?.callVoid(id, if (ok) "1" else "0", payload)
        }

        private fun onFetch(id: String, requestJson: String) {
            val request = try {
                buildRequest(requestJson)
            } catch (t: Throwable) {
                reply(id, false, t.message ?: "Неверный запрос")
                return
            }
            if (sourceBootstrap != null && calls.size >= 8) {
                reply(id, false, "Слишком много параллельных запросов источника")
                return
            }
            val client = if (request.followRedirects) http.client else http.noRedirects
            val call = client.newCall(request.request)
            calls += call
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    calls -= call
                    if (dead) return
                    Diag.w(TAG, "$name: ${request.request.method} ${request.request.url.redact()} — ${e.message ?: e.javaClass.simpleName}")
                    reply(id, false, e.message ?: e.javaClass.simpleName)
                }

                override fun onResponse(call: Call, response: Response) {
                    val payload = try {
                        response.use { encodeResponse(it, request.encoding) }
                    } catch (e: Exception) {
                        calls -= call
                        reply(id, false, e.message ?: e.javaClass.simpleName)
                        return
                    }
                    calls -= call
                    if (response.code >= 400) Diag.w(TAG, "$name: ${request.request.method} ${request.request.url.redact()} — HTTP ${response.code}")
                    reply(id, true, payload)
                }
            })
        }

        private fun onSniff(id: String, url: String, optionsJson: String) {
            val b = browser
            if (b == null) {
                reply(id, true, soraBrowserFailure(url, "networkFetch недоступен"))
                return
            }
            // Never mutate process-wide WebView proxy settings for a module request.
            b.sniffWhenPermitted(url, optionsJson, browserRouteAllowed) { result -> reply(id, true, result) }
        }

        private fun onTimer(id: String, ms: Long) = postDelayed(ms.coerceIn(0L, 10 * 60_000L)) {
            timerFire?.callVoid(id)
        }

        fun scheduleIdleClose() {
            if (dead) return
            synchronized(this) {
                idleTask?.cancel(false)
                idleTask = try {
                    executor.schedule(Runnable {
                        if (pending.isEmpty() && calls.isEmpty() && now() - lastUsed >= IDLE_MS - 1_000) {
                            synchronized(this@SoraRuntime) { if (engine === this@Engine) engine = null }
                            destroy()
                        }
                    }, IDLE_MS, TimeUnit.MILLISECONDS)
                } catch (_: RejectedExecutionException) {
                    null
                }
            }
        }

        /** A call timed out. If the script is stuck in a loop, the thread is abandoned and a fresh one is used next time. */
        fun abandonIfStuck() {
            val since = busySince
            if (since == 0L || now() - since < STUCK_MS) return
            val total = abandoned.incrementAndGet()
            Diag.w(TAG, "$name: скрипт завис, контекст будет создан заново (зависших потоков за сеанс: $total)")
            synchronized(this@SoraRuntime) { if (engine === this) engine = null }
            dead = true
            calls.forEach { it.cancel() }
            executor.shutdownNow()
            // QuickJS can't be stopped from outside here: a script in an endless loop keeps its thread busy until
            // the process ends. At the lowest priority it no longer takes CPU time from the UI and the player.
            worker?.let { runCatching { it.priority = Thread.MIN_PRIORITY } }
        }

        /** Runs on the engine thread. */
        private fun destroy() {
            dead = true
            calls.forEach { it.cancel() }
            runCatching { ctx?.destroy() }
            ctx = null
            invoke = null
            fetchDone = null
            timerFire = null
            executor.shutdown()
        }

        fun shutdown() {
            if (dead) return
            try {
                executor.execute { destroy() }
            } catch (_: RejectedExecutionException) {
            }
            dead = true
            calls.forEach { it.cancel() }
        }
    }

    private class BuiltRequest(val request: Request, val followRedirects: Boolean, val encoding: String?)

    private fun buildRequest(requestJson: String): BuiltRequest {
        val o = SoraResults.parseElement(requestJson) as? JsonObject ?: throw IOException("Неверный запрос")
        fun s(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        var url = s("url").orEmpty().trim()
        if (url.startsWith("//")) url = "https:$url"
        val httpUrl = url.toHttpUrlOrNull() ?: throw IOException("Invalid URL: ${url.take(200)}")
        val headers = Headers.Builder()
        (o["headers"] as? JsonObject)?.forEach { (k, v) ->
            val value = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
            runCatching { headers.add(k.trim(), value) }.onFailure { runCatching { headers.addUnsafeNonAscii(k.trim(), value) } }
        }
        if (headers["User-Agent"] == null) headers["User-Agent"] = SoraHttp.DESKTOP_UA
        val method = s("method")?.trim()?.uppercase()?.ifEmpty { null } ?: "GET"
        val bodyText = s("body")
        val body = when {
            method == "GET" || method == "HEAD" -> null
            bodyText != null -> {
                val type = headers["Content-Type"]?.toMediaTypeOrNull() ?: FORM
                bodyText.toByteArray(type.charset() ?: Charsets.UTF_8).toRequestBody(type)
            }
            method == "POST" || method == "PUT" || method == "PATCH" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        val request = Request.Builder().url(httpUrl).headers(headers.build()).method(method, body).build()
        val redirect = (o["redirect"] as? JsonPrimitive)?.booleanOrNull ?: true
        return BuiltRequest(request, redirect, s("encoding"))
    }

    private fun encodeResponse(r: Response, encoding: String?): String {
        val source = r.body.source()
        val limit = if (sourceBootstrap == null) MAX_BODY else HIKARI_MAX_BODY
        source.request(limit + 1)
        if (source.buffer.size > limit) throw IOException("Ответ сервера больше ${limit / 1024 / 1024} МБ")
        val bytes = source.buffer.readByteArray()
        val text = decode(bytes, encoding, r.body.contentType())
        val headers = buildJsonObject {
            r.headers.names().forEach { n ->
                if (sourceBootstrap != null && (n.equals("Set-Cookie", true) || n.equals("Set-Cookie2", true))) return@forEach
                val v = r.headers.values(n).joinToString(", ")
                put(n, v)
                if (n.lowercase() != n) put(n.lowercase(), v)
            }
        }
        return buildJsonObject {
            put("status", r.code)
            put("headers", headers)
            put("body", text)
            put("url", r.request.url.toString())
        }.toString()
    }

    companion object {
        private const val TAG = "Sora"
        private const val THREAD_STACK = 8L * 1024 * 1024
        private const val JS_STACK = 4 * 1024 * 1024
        private const val MAX_MEMORY_LIMIT = 192L * 1024 * 1024
        private const val MIN_MEMORY_LIMIT = 64L * 1024 * 1024

        /** The heap limit of one module: 192 MB as before, less on devices with little RAM. */
        private val memoryLimit: Int by lazy { memoryLimitFor(totalRamBytes()) }

        /** 1/16 of the device RAM, within 64–192 MB: from 3 GB of RAM up it stays 192 MB. Unknown RAM gives 192 MB. */
        internal fun memoryLimitFor(totalRam: Long?): Int {
            if (totalRam == null || totalRam <= 0L) return MAX_MEMORY_LIMIT.toInt()
            return (totalRam / 16).coerceIn(MIN_MEMORY_LIMIT, MAX_MEMORY_LIMIT).toInt()
        }

        private fun totalRamBytes(): Long? = runCatching {
            java.io.File("/proc/meminfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("MemTotal:") }
                    ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.times(1024)
            }
        }.getOrNull()
        private const val MAX_BODY = 12L * 1024 * 1024
        private const val HIKARI_MAX_BODY = 2L * 1024 * 1024
        private const val IDLE_MS = 3 * 60_000L
        private const val STUCK_MS = 8_000L
        /** Engines given up on as stuck since the start of the process (their threads may still be spinning). */
        private val abandoned = AtomicInteger()
        private const val MAX_LOG_LINES = 120
        private const val MAX_LOG_CHARS = 400
        private val FORM = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()

        /** Loads the QuickJS JNI library. Tests replace it to load a desktop build. */
        @Volatile var nativeLoader: () -> Unit = { com.whl.quickjs.android.QuickJSLoader.init() }
        @Volatile private var nativeReady = false

        private fun ensureNative() {
            if (nativeReady) return
            synchronized(this) {
                if (!nativeReady) {
                    nativeLoader()
                    nativeReady = true
                }
            }
        }

        val BOOTSTRAP: String by lazy {
            val stream = SoraRuntime::class.java.getResourceAsStream("/app/hikari/sora/bootstrap.js")
                ?: SoraRuntime::class.java.classLoader?.getResourceAsStream("app/hikari/sora/bootstrap.js")
                ?: error("bootstrap.js is missing")
            stream.use { it.readBytes().toString(Charsets.UTF_8) }
        }

        private fun now() = System.nanoTime() / 1_000_000

        private fun Array<out Any?>.str(i: Int): String = getOrNull(i)?.toString().orEmpty()

        private fun okhttp3.HttpUrl.redact(): String = "$scheme://$host${encodedPath.take(80)}"

        /** Module errors often carry a JS stack; the first line is what matters to the user. */
        fun cleanError(payload: String?): String {
            val text = payload?.trim().orEmpty()
            if (text.isEmpty()) return "Ошибка в скрипте модуля"
            return text.lineSequence().first().take(300)
        }

        fun base64(mode: String, input: String): String? = try {
            if (mode == "e") {
                Base64.getEncoder().encodeToString(input.toByteArray(Charsets.UTF_8))
            } else {
                var clean = input.filterNot { it.isWhitespace() }.replace('-', '+').replace('_', '/')
                clean = clean.trimEnd('=')
                if (clean.length % 4 == 1) return null
                clean += "=".repeat((4 - clean.length % 4) % 4)
                val bytes = Base64.getDecoder().decode(clean)
                strictUtf8(bytes) ?: String(bytes, Charsets.ISO_8859_1)
            }
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun strictUtf8(bytes: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }

        fun decode(bytes: ByteArray, encoding: String?, type: MediaType?): String {
            val explicit = encoding?.trim()?.takeIf { it.isNotEmpty() }?.let(::charsetOrNull)
            val charset = when {
                explicit != null && explicit != Charsets.UTF_8 -> explicit
                else -> type?.charset() ?: metaCharset(bytes) ?: Charsets.UTF_8
            }
            return String(bytes, charset).removePrefix("\uFEFF")
        }

        private fun charsetOrNull(name: String): Charset? {
            val n = name.lowercase().replace('_', '-')
            val alias = when (n) {
                "utf8" -> "utf-8"
                "cp1251", "win1251", "windows1251" -> "windows-1251"
                "latin1", "isolatin1" -> "iso-8859-1"
                "macosroman" -> "x-MacRoman"
                else -> n
            }
            return runCatching { Charset.forName(alias) }.getOrNull()
        }

        private val META_CHARSET = Regex("""<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)

        private fun metaCharset(bytes: ByteArray): Charset? {
            val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
            return META_CHARSET.find(head)?.groupValues?.get(1)?.let(::charsetOrNull)
        }
    }
}
