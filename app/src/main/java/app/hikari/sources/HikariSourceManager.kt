package app.hikari.sources

import android.util.AtomicFile
import app.hikari.catalog.CatalogAnime
import app.hikari.sora.SoraHttp
import app.hikari.sora.SoraRuntime
import app.hikari.util.Diag
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Interceptor
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Private storage for Hikari Sources. The downloaded code is not evaluated before confirmation. */
class HikariSourceManager internal constructor(
    private val dir: File,
    private val scope: CoroutineScope,
    private val catalogue: suspend (Long) -> CatalogAnime? = { null },
    /** User-Agent of the login WebView; null when unknown. */
    private val webUserAgent: () -> String? = { null },
    /** Builds the Cloudflare bypass interceptor over the package's browser profiles; null - no bypass (tests). */
    private val cloudflareBypass: ((HikariSessions) -> HikariCloudflareBypass)? = null,
    private val restrictedSourceAllowed: (Long) -> Boolean = { true },
    private val webViewAllowed: (Long) -> Boolean = { true },
) {
    class Pending internal constructor(val manifest: HikariManifest, internal val bytes: ByteArray)
    data class Installed(
        val manifest: HikariManifest,
        val enabled: Boolean,
        val settings: JsonObject = JsonObject(emptyMap()),
    )

    private data class Live(
        val metadata: Installed,
        val source: HikariSource?,
        val runtime: SoraRuntime?,
        val overrides: MutableStateFlow<JsonObject>,
        val bypass: HikariCloudflareBypass? = null,
    ) {
        fun close() {
            bypass?.close()
            runtime?.close()
        }
    }

    private val lock = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private val live = linkedMapOf<Long, Live>()
    private val _installed = MutableStateFlow<List<Installed>>(emptyList())
    val installed = _installed.asStateFlow()
    private val _sources = MutableStateFlow<List<HikariSource>>(emptyList())
    internal val sources = _sources.asStateFlow()
    private val installerPolicy = HikariNetwork(null)
    private val installer by lazy { SoraHttp(installerPolicy.client()).client }

    fun init() {
        scope.launch(Dispatchers.IO) {
            try {
                lock.withLock {
                    dir.listFiles().orEmpty().filter { it.extension == "hikari" }.forEach { file ->
                        try {
                            val pkg = AtomicFile(file).openRead().use(HikariPackage::read)
                            if (file.nameWithoutExtension == pkg.manifest.sourceId.toString()) {
                                val id = pkg.manifest.sourceId
                                live[id] = create(pkg, !disabled(id).exists(), readSettings(id))
                            }
                        } catch (e: IOException) {
                            Diag.w(TAG, "Не удалось прочитать установленный пакет ${file.name}", e)
                        }
                    }
                    publish()
                }
            } finally {
                ready.complete(Unit)
            }
        }
    }

    suspend fun awaitReady() = ready.await()

    suspend fun prepare(open: () -> InputStream?): Pending = withContext(Dispatchers.IO) {
        val input = open() ?: throw HikariPackageException("Не удалось открыть файл .hikari")
        input.use(::prepareStream)
    }

    suspend fun prepareLink(value: String): Pending = withContext(Dispatchers.IO) {
        try {
            val url = installerPolicy.requireUrl(value)
            installer.newCall(Request.Builder().url(url).build()).await().use { response ->
                if (!response.isSuccessful) throw HikariPackageException("Не удалось скачать пакет: сервер ответил HTTP ${response.code}")
                response.body.byteStream().use(::prepareStream)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HikariPackageException) {
            throw e
        } catch (e: IOException) {
            Diag.w(TAG, "Не удалось скачать пакет", e)
            throw HikariPackageException("Не удалось скачать .hikari. Проверьте HTTPS-ссылку и подключение.", e)
        }
    }

    private fun prepareStream(input: InputStream): Pending {
        val bytes = HikariPackage.archiveBytes(input)
        return Pending(HikariPackage.read(bytes.inputStream()).manifest, bytes)
    }

    suspend fun install(pending: Pending): HikariManifest = withContext(Dispatchers.IO) {
        awaitReady()
        val pkg = HikariPackage.read(pending.bytes.inputStream())
        val id = pkg.manifest.sourceId
        lock.withLock {
            val previous = live[id]
            if (previous != null && previous.metadata.manifest.id != pkg.manifest.id) {
                throw HikariPackageException("ID источника конфликтует с уже установленным пакетом")
            }
            if (previous != null && pkg.manifest.version < previous.metadata.manifest.version) {
                throw HikariPackageException("Уже установлена более новая версия этого источника")
            }
            if (!dir.isDirectory && !dir.mkdirs()) throw HikariPackageException("Не удалось создать папку источников")
            val next = create(pkg, previous?.metadata?.enabled ?: true, previous?.overrides?.value ?: EMPTY_SETTINGS)
            try {
                write(archive(id), pending.bytes)
            } catch (e: IOException) {
                next.close()
                throw HikariPackageException("Не удалось сохранить пакет .hikari", e)
            }
            live.put(id, next)?.close()
            publish()
            pkg.manifest
        }
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        awaitReady()
        lock.withLock {
            val installed = live[id] ?: return@withLock
            if (installed.metadata.enabled == enabled) return@withLock
            val pkg = archive(id).openRead().use(HikariPackage::read)
            val next = create(pkg, enabled, installed.overrides.value)
            try {
                val marker = disabled(id)
                if (enabled) {
                    if (marker.exists() && !marker.delete()) throw IOException("Не удалось включить источник")
                } else if (!marker.exists() && !marker.createNewFile()) {
                    throw IOException("Не удалось выключить источник")
                }
            } catch (e: IOException) {
                next.close()
                throw e
            }
            live.put(id, next)?.close()
            publish()
        }
    }

    suspend fun setSetting(id: Long, key: String, value: JsonElement) = withContext(Dispatchers.IO) {
        awaitReady()
        lock.withLock {
            val current = live[id] ?: throw HikariPackageException("Источник больше не установлен")
            val field = current.metadata.manifest.settings.firstOrNull { it.key == key }
            if (field == null || !field.accepts(value)) {
                throw HikariPackageException("Недопустимое значение настройки источника")
            }
            val next = JsonObject(current.overrides.value + (key to value))
            if (next != current.overrides.value) {
                write(settingsFile(id), next.toString().toByteArray(Charsets.UTF_8))
                current.overrides.value = next
                publish()
            }
        }
    }

    suspend fun remove(id: Long) = withContext(Dispatchers.IO) {
        awaitReady()
        lock.withLock {
            if (id !in live) return@withLock
            val file = archive(id)
            file.delete()
            if (file.baseFile.exists()) throw IOException("Не удалось удалить пакет .hikari")
            disabled(id).delete()
            settingsFile(id).delete()
            live.remove(id)?.close()
            publish()
        }
    }

    private suspend fun create(pkg: HikariPackage, enabled: Boolean, saved: JsonObject): Live {
        val metadata = Installed(pkg.manifest, enabled)
        val overrides = MutableStateFlow(saved)
        if (!enabled) return Live(metadata, null, null, overrides)
        val sourceId = pkg.manifest.sourceId
        val network = HikariNetwork(pkg.manifest.domains.toSet()) { restrictedSourceAllowed(sourceId) }
        val sessions = HikariSessions(sourceId) { webViewAllowed(sourceId) }
        val login = pkg.manifest.loginUrl?.let { url ->
            runCatching { network.requireUrl(url) }
                .onFailure { Diag.w(TAG, "Некорректный адрес входа источника", it) }
                .getOrNull()
        }
        val session = login?.let { url ->
            withContext(Dispatchers.Main) {
                runCatching { sessions.open(url) }
                    .onFailure { Diag.w(TAG, "Не удалось открыть отдельный профиль источника", it) }
                    .getOrNull()
            }
        }
        val bypass = cloudflareBypass?.invoke(sessions)
        val client = network.client(
            cookies = sessions,
            sessionDiagnostics = login?.let { HikariSessionDiagnostics(it.host) { message -> Diag.w(TAG, message) } },
            loginUserAgent = webUserAgent()?.takeIf { it.isNotBlank() }?.let { HikariLoginUserAgent(sessions::has, it) },
            // The profile can supply cookies to the safe HTTP client without opening a
            // browser. Do not start a global WebView check for a split source route.
            cloudflareBypass = bypass?.let { check ->
                Interceptor { chain ->
                    if (sessions.isWebViewAllowed()) check.intercept(chain) else chain.proceed(chain.request())
                }
            },
        )
        // Keep individual exchanges short, but include the browser check in the total call budget.
        val httpClient = client.newBuilder()
            .connectTimeout(if (pkg.manifest.torrents) 5L else 15L, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(if (pkg.manifest.torrents) 5L else 20L, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val httpTimeout = if (bypass != null) 60L else if (pkg.manifest.torrents) 5L else 30L
        val runtime = SoraRuntime(pkg.manifest.name, { pkg.script }, SoraHttp(httpClient, httpTimeout), sourceBootstrap = bootstrap)
        val source = HikariSource(pkg.manifest, network, catalogue, session) { method, args ->
            val settings = pkg.manifest.resolveSettings(overrides.value)
            val timeout = when {
                bypass != null && method in RETRYABLE_METHODS -> 90_000L
                pkg.manifest.torrents && method in CATALOGUE_METHODS -> 20_000L
                else -> CALL_TIMEOUT_MS
            }
            runtime.call(method, listOf(args, settings.toString()), timeout)
        }
        return Live(metadata, source, runtime, overrides, bypass)
    }

    private fun archive(id: Long) = AtomicFile(File(dir, "$id.hikari"))
    private fun disabled(id: Long) = File(dir, "$id.disabled")
    private fun settingsFile(id: Long) = AtomicFile(File(dir, "$id.settings.json"))

    private fun readSettings(id: Long): JsonObject = try {
        val text = settingsFile(id).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        Json.decodeFromString<JsonObject>(text)
    } catch (_: java.io.FileNotFoundException) {
        EMPTY_SETTINGS
    } catch (e: Exception) {
        Diag.w(TAG, "Не удалось прочитать настройки источника $id", e)
        EMPTY_SETTINGS
    }

    private fun write(file: AtomicFile, bytes: ByteArray) {
        val out = file.startWrite()
        try {
            out.write(bytes)
            out.fd.sync()
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    private fun publish() {
        val ordered = live.values.sortedBy { it.metadata.manifest.name.lowercase() }
        _sources.value = ordered.mapNotNull { it.source }
        _installed.value = ordered.map { live ->
            val installed = live.metadata
            installed.copy(settings = installed.manifest.resolveSettings(live.overrides.value))
        }
    }

    private companion object {
        const val TAG = "Hikari Sources"
        const val CALL_TIMEOUT_MS = 12_000L
        val CATALOGUE_METHODS = setOf("search", "popular", "findTitle", "episodes", "streams")
        val RETRYABLE_METHODS = CATALOGUE_METHODS + setOf("latest", "details", "resolveTorrent")
        val EMPTY_SETTINGS = JsonObject(emptyMap())
        val bootstrap by lazy {
            checkNotNull(HikariSourceManager::class.java.getResourceAsStream("/app/hikari/sources/bootstrap.js")) {
                "Hikari Sources bootstrap is missing"
            }.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}
