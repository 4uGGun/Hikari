package app.hikari.sora

import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException

/** A module listed by a Sora module library. */
@Serializable
data class SoraRepoEntry(
    val name: String,
    val manifestUrl: String,
    val iconUrl: String = "",
    val category: String = "",
    val language: String = "",
    val version: String = "",
    val author: String = "",
    val discontinued: Boolean = false,
) {
    /** Hikari plays video: manga, novels and books are not offered by default. */
    val isVideo: Boolean get() = SoraRepoParser.isVideo(category)
}

/**
 * A Sora module library added like a repository: all its modules are listed in «Источники → Расширения»
 * with an «Добавить» button, no web page needed.
 */
@Serializable
data class SoraRepo(
    /** What was added: the library page (as in sora://default_page) or the list itself. */
    val url: String,
    /** The JSON list the modules were read from; equals [url] when they were found on the page. */
    val indexUrl: String,
    val name: String,
    val modules: List<SoraRepoEntry> = emptyList(),
    val updatedAt: Long = 0,
)

/** A downloaded page; [url] is where the redirects ended. */
class SoraPage(val url: String, val text: String)

/** Finds the list of modules of a library in the shapes libraries publish it. */
object SoraRepoParser {
    private val LIST_KEYS = listOf("modules", "data", "items", "list", "sources", "results", "library")
    private val MANIFEST_KEYS = listOf("manifestUrl", "manifestURL", "manifest_url", "manifest", "jsonUrl", "jsonURL", "moduleUrl", "moduleURL")
    private val LINK_KEYS = listOf("url", "link", "href", "json")
    private val NAME_KEYS = listOf("name", "sourceName", "title", "displayName")
    private val ICON_KEYS = listOf("iconUrl", "iconURL", "icon", "logo", "image")
    private val NOT_VIDEO = listOf("manga", "novel", "book", "comic", "manhwa", "manhua", "webtoon", "ranobe")
    private val DEAD = setOf("discontinued", "dead", "broken", "deprecated", "inactive", "offline", "removed")
    private val MODULE_LINK = Regex("""(?:sora|luna|shirox)://(?:module|addmodule|add-module|add_module|install)\?[^"'<>\s]+""", RegexOption.IGNORE_CASE)
    private val JSON_REF = Regex("""["'(=]([^"'()\s<>=]*?\.json(?:\?[^"'()\s<>]*)?)["')\s>]""")
    private val META_REFRESH = Regex("""<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]*>""", RegexOption.IGNORE_CASE)
    private val REFRESH_URL = Regex("""url\s*=\s*([^"'>;]+)""", RegexOption.IGNORE_CASE)
    private val TITLE = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val INDEX_FILE = Regex("""(modules?|library|catalog|catalogue|repo|index|list)[^/]*\.json$""", RegexOption.IGNORE_CASE)
    private val NOT_MODULES = setOf("manifest.json", "package.json", "package-lock.json", "tsconfig.json", "composer.json", "site.webmanifest")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun isVideo(category: String): Boolean {
        val c = category.lowercase()
        return NOT_VIDEO.none { it in c }
    }

    data class Index(val name: String?, val modules: List<SoraRepoEntry>)

    /** What an HTML page offers: its title, module links found on it and where a list may be. */
    data class Scan(val title: String?, val modules: List<SoraRepoEntry>, val indexRefs: List<String>, val redirects: List<String>, val jsonRefs: List<String>)

    /** A JSON list of modules (an array, or an object with an array of them); null when [text] is not one. */
    fun parseIndex(text: String, baseUrl: String): Index? {
        val root = parse(text) ?: return null
        val (list, name) = when (root) {
            is JsonArray -> root to null
            is JsonObject -> {
                if (isManifest(root)) return null
                val arr = LIST_KEYS.firstNotNullOfOrNull { root[it] as? JsonArray }
                    ?: root.values.filterIsInstance<JsonArray>().maxByOrNull { it.size }
                    ?: return null
                arr to (root.text("name") ?: root.text("title") ?: root.text("repoName"))
            }
            else -> return null
        }
        val modules = list.mapNotNull { entry(it, baseUrl) }.distinctBy { it.manifestUrl }
        return if (modules.isEmpty()) null else Index(name?.take(80), modules)
    }

    /** A single module manifest at [url] as a list entry. */
    fun manifestEntry(text: String, url: String): SoraRepoEntry? {
        val root = parse(text) as? JsonObject ?: return null
        if (!isManifest(root)) return null
        return SoraRepoEntry(
            name = root.text("sourceName") ?: nameFromUrl(url),
            manifestUrl = url,
            iconUrl = root.text("iconUrl")?.let { resolve(url, it) }.orEmpty(),
            category = root.text("type").orEmpty(),
            language = root.text("language").orEmpty(),
            version = root.text("version").orEmpty(),
            author = (root.text("author") ?: (root["author"] as? JsonObject)?.text("name")).orEmpty(),
        )
    }

    fun scanHtml(html: String, pageUrl: String): Scan {
        val title = TITLE.find(html)?.groupValues?.get(1)?.let(::unescape)?.replace(Regex("""\s+"""), " ")?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
        val modules = LinkedHashMap<String, SoraRepoEntry>()
        MODULE_LINK.findAll(html).forEach { m ->
            val url = (SoraLinks.parse(unescape(m.value)) as? SoraLinks.Module)?.url ?: return@forEach
            modules.getOrPut(url) { SoraRepoEntry(nameFromUrl(url), url) }
        }
        val redirects = META_REFRESH.findAll(html).mapNotNull { tag ->
            REFRESH_URL.find(tag.value)?.groupValues?.get(1)?.trim()?.let { resolve(pageUrl, unescape(it)) }
        }.distinct().toList()
        val indexRefs = LinkedHashSet<String>()
        val jsonRefs = LinkedHashSet<String>()
        // Module links are read above; their encoded manifest urls must not count as lists.
        JSON_REF.findAll(MODULE_LINK.replace(html, " ")).forEach { m ->
            val url = resolve(pageUrl, unescape(m.groupValues[1])) ?: return@forEach
            if (url in modules) return@forEach
            val file = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()?.lowercase() ?: return@forEach
            if (file in NOT_MODULES) return@forEach
            if (INDEX_FILE.containsMatchIn(file)) indexRefs += url else jsonRefs += url
        }
        return Scan(title, modules.values.toList(), indexRefs.toList(), redirects, jsonRefs.toList())
    }

    /** Where libraries usually keep the list, next to the page and at the site root. */
    fun candidates(pageUrl: String): List<String> {
        val url = pageUrl.toHttpUrlOrNull() ?: return emptyList()
        return listOf("modules.json", "../modules.json", "/modules.json", "/api/modules.json")
            .mapNotNull { url.resolve(it)?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString() }
            .distinct()
    }

    fun nameFromUrl(url: String): String {
        val file = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotBlank() } ?: return url
        return file.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
            .replaceFirstChar { it.uppercase() }
            .ifBlank { url }
    }

    private fun isManifest(o: JsonObject): Boolean =
        (o.containsKey("scriptUrl") || o.containsKey("scriptURL")) && o.containsKey("sourceName") && LIST_KEYS.none { o[it] is JsonArray }

    private fun parse(text: String): JsonElement? = runCatching { json.parseToJsonElement(text.removePrefix("\uFEFF").trim()) }.getOrNull()

    private fun entry(e: JsonElement, base: String): SoraRepoEntry? = when (e) {
        is JsonPrimitive -> e.contentOrNull?.let { link(base, it) }?.takeIf(::isJsonUrl)?.let { SoraRepoEntry(nameFromUrl(it), it) }
        is JsonObject -> {
            val url = MANIFEST_KEYS.firstNotNullOfOrNull { k -> e.text(k)?.let { link(base, it) } }
                ?: LINK_KEYS.firstNotNullOfOrNull { k -> e.text(k)?.let { link(base, it) }?.takeIf { isJsonUrl(it) || "manifest" in it.lowercase() } }
            url?.let {
                SoraRepoEntry(
                    name = (NAME_KEYS.firstNotNullOfOrNull { k -> e.text(k) } ?: nameFromUrl(it)).take(80),
                    manifestUrl = it,
                    iconUrl = ICON_KEYS.firstNotNullOfOrNull { k -> e.text(k)?.let { v -> resolve(base, v) } }.orEmpty(),
                    category = (e.text("category") ?: e.text("type") ?: e.text("contentType")).orEmpty(),
                    language = (e.text("language") ?: e.text("lang")).orEmpty(),
                    version = e.text("version").orEmpty(),
                    author = (e.text("author") ?: (e["author"] as? JsonObject)?.text("name") ?: e.text("authorName")).orEmpty(),
                    discontinued = listOf("discontinued", "deprecated", "broken", "disabled").any { k -> (e[k] as? JsonPrimitive)?.booleanOrNull == true } ||
                        e.text("status")?.lowercase() in DEAD,
                )
            }
        }
        else -> null
    }

    /** A module link in a list: a manifest url (maybe relative) or a sora://module link. */
    private fun link(base: String, raw: String): String? {
        (SoraLinks.parse(raw) as? SoraLinks.Module)?.let { return it.url }
        return resolve(base, raw)
    }

    private fun resolve(base: String, raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.startsWith("data:") || s.startsWith("javascript:")) return null
        val url = base.toHttpUrlOrNull()?.resolve(s) ?: s.toHttpUrlOrNull() ?: return null
        return url.toString()
    }

    private fun isJsonUrl(url: String): Boolean = url.toHttpUrlOrNull()?.encodedPath?.lowercase()?.endsWith(".json") == true

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private fun unescape(s: String): String = s
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&#x2F;", "/").replace("&#47;", "/")
}

/** Sora module libraries added like repositories; saved in `sora/repos.json`. */
class SoraRepoManager(
    private val dir: File,
    private val scope: CoroutineScope,
    private val fetch: (url: String, limit: Long) -> SoraPage,
) {
    private val file = File(dir, "repos.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val _repos = MutableStateFlow<List<SoraRepo>>(emptyList())
    val repos: StateFlow<List<SoraRepo>> = _repos.asStateFlow()

    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /**
     * Reads the saved libraries. The single library page of older versions ([legacyPage]) becomes a library
     * when a list is found on it; stale lists are refreshed.
     */
    fun init(legacyPage: String?, onLegacyConverted: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                if (file.exists()) _repos.value = json.decodeFromString<List<SoraRepo>>(file.readText())
            } catch (e: Exception) {
                Diag.w(TAG, "Не удалось прочитать каталоги модулей: ${e.message}")
            }
            if (legacyPage != null && _repos.value.none { it.url == legacyPage }) {
                try {
                    add(legacyPage)
                    onLegacyConverted()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Diag.i(TAG, "Страница каталога осталась страницей: ${e.message}")
                }
            }
            val now = System.currentTimeMillis()
            if (_repos.value.any { now - it.updatedAt > STALE_MS }) refresh()
        }
    }

    /** Adds the library at [input] (a page, a list or a sora://default_page link); throws when it has no modules. */
    suspend fun add(input: String): SoraRepo = withContext(Dispatchers.IO) {
        val url = normalize(input)
        val repo = resolve(url, null)
        mutex.withLock {
            _repos.update { list -> list.filterNot { it.url == repo.url || it.indexUrl == repo.indexUrl } + repo }
            save()
        }
        _errors.update { it - repo.url }
        Diag.i(TAG, "Каталог «${repo.name}»: ${repo.modules.size} модулей (${repo.indexUrl})")
        repo
    }

    suspend fun remove(url: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            _repos.update { list -> list.filterNot { it.url == url } }
            save()
        }
        _errors.update { it - url }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        if (_refreshing.value || _repos.value.isEmpty()) return@withContext
        _refreshing.value = true
        try {
            for (repo in _repos.value) {
                try {
                    val fresh = resolve(repo.url, repo)
                    mutex.withLock {
                        _repos.update { list -> list.map { if (it.url == repo.url) fresh else it } }
                        save()
                    }
                    _errors.update { it - repo.url }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _errors.update { it + (repo.url to (e.message ?: e.javaClass.simpleName)) }
                }
            }
        } finally {
            _refreshing.value = false
        }
    }

    fun refreshAsync() {
        scope.launch { runCatching { refresh() } }
    }

    private fun save() {
        dir.mkdirs()
        val tmp = File(dir, "repos.json.tmp")
        tmp.writeText(json.encodeToString(_repos.value))
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    /**
     * Looks for the list: the link itself, the usual places next to a page, the lists and redirects the page
     * points to. Module links found on pages are the last resort.
     */
    internal fun resolve(url: String, previous: SoraRepo?): SoraRepo {
        val now = System.currentTimeMillis()
        if (previous != null && previous.indexUrl != previous.url) {
            val idx = runCatching { fetch(previous.indexUrl, MAX_INDEX) }.getOrNull()?.let { SoraRepoParser.parseIndex(it.text, it.url) }
            if (idx != null) return previous.copy(modules = idx.modules, name = idx.name ?: previous.name, updatedAt = now)
        }
        val queue = ArrayDeque<String>().apply { add(url) }
        val seen = HashSet<String>()
        val found = LinkedHashMap<String, SoraRepoEntry>()
        var title: String? = null
        var firstError: Exception? = null
        var fetches = 0
        while (queue.isNotEmpty() && fetches < MAX_FETCHES) {
            val next = queue.removeFirst()
            if (!seen.add(next.substringBefore('#'))) continue
            fetches++
            val page = try {
                fetch(next, MAX_INDEX)
            } catch (e: IOException) {
                if (next == url) firstError = e
                continue
            }
            val body = page.text.trimStart()
            if (body.startsWith("{") || body.startsWith("[")) {
                SoraRepoParser.parseIndex(body, page.url)?.let { idx ->
                    val name = idx.name ?: title ?: previous?.name ?: hostName(url)
                    return SoraRepo(url = url, indexUrl = page.url, name = name, modules = idx.modules, updatedAt = now)
                }
                SoraRepoParser.manifestEntry(body, page.url)?.let { found.putIfAbsent(it.manifestUrl, it) }
                continue
            }
            val scan = SoraRepoParser.scanHtml(page.text, page.url)
            if (title == null) title = scan.title
            scan.modules.forEach { found.putIfAbsent(it.manifestUrl, it) }
            val ahead = scan.indexRefs + SoraRepoParser.candidates(page.url) + scan.redirects
            ahead.asReversed().forEach { queue.addFirst(it) }
            queue.addAll(scan.jsonRefs.take(4))
        }
        if (found.isNotEmpty()) {
            return SoraRepo(url = url, indexUrl = url, name = title ?: previous?.name ?: hostName(url), modules = found.values.toList(), updatedAt = now)
        }
        throw firstError ?: IOException("На странице нет списка модулей Sora")
    }

    companion object {
        private const val TAG = "Sora"
        private const val MAX_INDEX = 4L * 1024 * 1024
        private const val MAX_FETCHES = 10
        private const val STALE_MS = 12 * 60 * 60 * 1000L

        fun normalize(input: String): String {
            val s = input.trim()
            val page = (SoraLinks.parse(s) as? SoraLinks.Library)?.url ?: s
            return SoraModuleManager.normalizeUrl(page)
        }

        private fun hostName(url: String): String = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: "Каталог модулей"
    }
}

/** «anime», «movies/shows» and the like in Russian. */
fun soraCategoryText(category: String): String = category.split('/', ',', '|', '&').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.joinToString(", ") {
    when (it) {
        "anime" -> "аниме"
        "movies", "movie", "films", "film" -> "фильмы"
        "shows", "show", "tv", "series" -> "сериалы"
        "live" -> "эфир"
        "torrent", "torrents" -> "торренты"
        "manga", "mangas" -> "манга"
        "novel", "novels" -> "ранобэ"
        "cartoons", "cartoon" -> "мультфильмы"
        "sports", "sport" -> "спорт"
        else -> it
    }
}
