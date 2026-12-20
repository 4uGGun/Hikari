package app.hikari.sora

import android.content.Context
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/** Installed Sora modules: manifests in `sora/modules.json`, scripts in `sora/<id>.js`. */
class SoraModuleManager(
    context: Context,
    baseClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val browser: SoraBrowser?,
    private val dir: File = File(context.filesDir, "sora"),
    private val clientForSource: (Long) -> OkHttpClient = { baseClient },
    private val webViewAllowed: (Long) -> Boolean = { true },
) {
    // Module manifests, updates and repository downloads have no playback source identity.
    val http = SoraHttp(baseClient)
    private val index = File(dir, "modules.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private val _loaded = MutableStateFlow(false)

    /** Becomes true once the saved module list has been read. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _modules = MutableStateFlow<List<SoraModule>>(emptyList())
    val modules: StateFlow<List<SoraModule>> = _modules.asStateFlow()

    /** Ids of modules that are being updated right now. */
    private val _updating = MutableStateFlow<Set<Long>>(emptySet())
    val updating: StateFlow<Set<Long>> = _updating.asStateFlow()

    /** Modules with a newer version on the server: id → that version. */
    private val _updates = MutableStateFlow<Map<Long, String>>(emptyMap())
    val updates: StateFlow<Map<Long, String>> = _updates.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val live = HashMap<Long, Pair<SoraModule, SoraSource>>()

    /** Enabled modules as sources. A source is recreated when its module changes. */
    val sources: StateFlow<List<SoraSource>> = modules
        .map { list -> sync(list) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun init() {
        scope.launch(Dispatchers.IO) {
            try {
                if (index.exists()) {
                    _modules.value = json.decodeFromString<List<SoraModule>>(index.readText())
                        .filter { scriptFile(it.id).exists() }
                }
            } catch (e: Exception) {
                Diag.e(TAG, "Не удалось прочитать список модулей", e)
            } finally {
                ready.complete(Unit)
                _loaded.value = true
            }
            // Like the extension repositories at start: find out quietly which modules have updates.
            delay(START_CHECK_DELAY_MS)
            runCatching { checkUpdates() }
        }
    }

    /**
     * Downloads only the manifests and remembers which modules have a different (newer) version.
     * Returns the number of modules with updates.
     */
    suspend fun checkUpdates(): Int = withContext(Dispatchers.IO) {
        if (!_checking.compareAndSet(expect = false, update = true)) return@withContext _updates.value.size
        try {
            val found = java.util.concurrent.ConcurrentHashMap<Long, String>()
            val semaphore = kotlinx.coroutines.sync.Semaphore(4)
            coroutineScope {
                _modules.value.map { m ->
                    async {
                        semaphore.withPermit {
                            try {
                                val remote = SoraManifest.parse(download(m.manifestUrl, MAX_MANIFEST))
                                if (isNewerVersion(remote.version, m.manifest.version)) found[m.id] = remote.version
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Diag.w(TAG, "«${m.displayName}»: не удалось проверить обновление", e)
                            }
                        }
                    }
                }.awaitAll()
            }
            _updates.value = found.filterKeys { id -> _modules.value.any { it.id == id } }
            found.size
        } finally {
            _checking.value = false
        }
    }

    suspend fun awaitReady() = ready.await()

    fun get(id: Long): SoraModule? = _modules.value.firstOrNull { it.id == id }

    private fun sync(list: List<SoraModule>): List<SoraSource> = synchronized(live) {
        val wanted = list.filter { it.enabled }.associateBy { it.id }
        val iterator = live.entries.iterator()
        while (iterator.hasNext()) {
            val (id, pair) = iterator.next()
            val m = wanted[id]
            if (m == null || m.updatedAt != pair.first.updatedAt || m.manifest != pair.first.manifest) {
                pair.second.close()
                iterator.remove()
            }
        }
        wanted.values.map { m ->
            live.getOrPut(m.id) {
                // This is the identity exposed by SoraSource.id, even across a module update.
                // The same scoped client supplies script fetch() and non-async HTML requests.
                val sourceId = m.id
                val moduleHttp = SoraHttp(clientForSource(sourceId))
                val runtime = SoraRuntime(
                    m.manifest.sourceName, { scriptFile(sourceId).readText() }, moduleHttp, browser,
                    browserRouteAllowed = { webViewAllowed(sourceId) },
                )
                m to SoraSource(m, runtime, moduleHttp)
            }.second
        }.sortedBy { it.name.lowercase() }
    }

    private fun scriptFile(id: Long) = File(dir, "$id.js")

    /** Adds (or reinstalls) the module whose manifest is at [input]. */
    suspend fun add(input: String): SoraModule = withContext(Dispatchers.IO) {
        val url = normalizeUrl(input)
        mutex.withLock {
            val (manifest, script) = fetch(url)
            val existing = _modules.value.firstOrNull { it.manifestUrl == url }
            val now = System.currentTimeMillis()
            val module = SoraModule(url, manifest, addedAt = existing?.addedAt ?: now, updatedAt = now, enabled = true)
            write(module, script)
            Diag.i(TAG, "Добавлен модуль «${manifest.sourceName}» ${manifest.version} ($url)")
            module
        }
    }

    /** Downloads only the manifest: what will be added (for the confirmation dialog). */
    suspend fun preview(input: String): Pair<String, SoraManifest> = withContext(Dispatchers.IO) {
        val url = normalizeUrl(input)
        val manifest = SoraManifest.parse(download(url, MAX_MANIFEST))
        if (manifest.novel || manifest.type.equals("novel", true) || manifest.type.equals("novels", true)) {
            throw IOException("Это модуль для новелл — Hikari поддерживает только видео")
        }
        url to manifest
    }

    /** The installed module added from [manifestUrl], if any. */
    fun installed(manifestUrl: String): SoraModule? = _modules.value.firstOrNull { it.manifestUrl == manifestUrl }

    /** Checks the module's manifest and script; returns true when something changed. */
    suspend fun update(id: Long): Boolean = withContext(Dispatchers.IO) {
        val module = get(id) ?: return@withContext false
        _updating.update { it + id }
        try {
            mutex.withLock {
                val (manifest, script) = fetch(module.manifestUrl)
                val old = scriptFile(id).takeIf { it.exists() }?.readText()
                val changed = script != old || manifest != module.manifest
                if (changed) {
                    write(module.copy(manifest = manifest, updatedAt = System.currentTimeMillis()), script)
                    Diag.i(TAG, "Обновлён модуль «${manifest.sourceName}» ${module.manifest.version} → ${manifest.version}")
                }
                _updates.update { it - id }
                changed
            }
        } finally {
            _updating.update { it - id }
        }
    }

    /** Updates every module (or only [ids]). Returns the number of updated modules and the errors. */
    suspend fun updateAll(ids: Set<Long>? = null): Pair<Int, List<String>> {
        var updated = 0
        val errors = mutableListOf<String>()
        for (m in _modules.value.filter { ids == null || it.id in ids }) {
            try {
                if (update(m.id)) updated++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, "Не удалось обновить «${m.displayName}»", e)
                errors += "${m.displayName}: ${e.message}"
            }
        }
        return updated to errors
    }

    suspend fun remove(id: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val m = get(id) ?: return@withLock
            _modules.update { list -> list.filterNot { it.id == id } }
            _updates.update { it - id }
            save()
            scriptFile(id).delete()
            Diag.i(TAG, "Удалён модуль «${m.displayName}»")
        }
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            _modules.update { list -> list.map { if (it.id == id) it.copy(enabled = enabled) else it } }
            save()
        }
    }

    private fun write(module: SoraModule, script: String) {
        dir.mkdirs()
        val tmp = File(dir, "${module.id}.js.tmp")
        tmp.writeText(script)
        if (!tmp.renameTo(scriptFile(module.id))) {
            scriptFile(module.id).writeText(script)
            tmp.delete()
        }
        _modules.update { list ->
            val i = list.indexOfFirst { it.id == module.id }
            if (i >= 0) list.toMutableList().also { it[i] = module } else list + module
        }
        save()
    }

    private fun save() {
        dir.mkdirs()
        val tmp = File(dir, "modules.json.tmp")
        tmp.writeText(json.encodeToString(_modules.value))
        if (!tmp.renameTo(index)) {
            index.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun fetch(url: String): Pair<SoraManifest, String> {
        val parsed = SoraManifest.parse(download(url, MAX_MANIFEST))
        if (parsed.novel || parsed.type.equals("novel", true) || parsed.type.equals("novels", true)) {
            throw IOException("Это модуль для новелл — Hikari поддерживает только видео")
        }
        val scriptUrl = url.toHttpUrlOrNull()?.resolve(parsed.scriptUrl.trim())?.toString()
            ?: throw IOException("Неверная ссылка на скрипт: ${parsed.scriptUrl.take(200)}")
        val script = download(scriptUrl, MAX_SCRIPT)
        if ("searchResults" !in script) throw IOException("Скрипт не похож на модуль Sora: нет функции searchResults")
        return parsed.copy(scriptUrl = scriptUrl) to script
    }

    private fun download(url: String, limit: Long): String = fetchPage(url, limit).text

    /** Downloads a text page of at most [limit] bytes; also used for module libraries. */
    fun fetchPage(url: String, limit: Long): SoraPage {
        val request = Request.Builder()
            .url(url.toHttpUrlOrNull() ?: throw IOException("Неверная ссылка: ${url.take(200)}"))
            .header("User-Agent", SoraHttp.DESKTOP_UA)
            .header("Cache-Control", "no-cache")
            .build()
        http.client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Сервер ответил HTTP ${r.code} (${r.request.url.host})")
            val source = r.body.source()
            source.request(limit + 1)
            if (source.buffer.size > limit) throw IOException("Файл слишком большой (${url.substringAfterLast('/').take(60)})")
            return SoraPage(r.request.url.toString(), source.buffer.readByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF"))
        }
    }

    companion object {
        private const val TAG = "Sora"
        private const val START_CHECK_DELAY_MS = 4_000L

        /**
         * Whether [remote] is a newer version than [local]: "1.10" > "1.9", "v2.0.1" > "2.0".
         * Versions that are not numbers count as newer when they simply differ.
         */
        fun isNewerVersion(remote: String, local: String): Boolean {
            val r = remote.trim().removePrefix("v").removePrefix("V")
            val l = local.trim().removePrefix("v").removePrefix("V")
            if (r.isEmpty() || r == l) return false
            val rp = r.split('.', '-', '_', ' ').map { it.toIntOrNull() }
            val lp = l.split('.', '-', '_', ' ').map { it.toIntOrNull() }
            if (rp.any { it == null } || lp.any { it == null }) return r != l
            for (i in 0 until maxOf(rp.size, lp.size)) {
                val a = rp.getOrNull(i) ?: 0
                val b = lp.getOrNull(i) ?: 0
                if (a != b) return a > b
            }
            return false
        }
        private const val MAX_MANIFEST = 512L * 1024
        private const val MAX_SCRIPT = 6L * 1024 * 1024

        /** Accepts manifest links as people paste them: GitHub "blob" pages, links in quotes or with spaces. */
        fun normalizeUrl(input: String): String {
            var s = input.trim().trim('"', '\'', '<', '>', '(', ')').trim()
            // sora://module?url=… pasted as is.
            (SoraLinks.parse(s) as? SoraLinks.Module)?.let { s = it.url }
            Regex("""https?://\S+""").find(s)?.let { s = it.value.trimEnd('"', '\'', '>', ')', ',', '.') }
            val github = Regex("""^https?://github\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$""").find(s)
            if (github != null) {
                val (user, repo, rest) = github.destructured
                s = "https://raw.githubusercontent.com/$user/$repo/$rest"
            }
            val url = s.toHttpUrlOrNull() ?: throw IOException("Вставьте ссылку на JSON-манифест модуля (https://…)")
            return url.toString()
        }
    }
}
