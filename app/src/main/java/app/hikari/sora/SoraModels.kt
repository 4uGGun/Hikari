package app.hikari.sora

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.security.MessageDigest

/** Module manifest in the format used by the Sora / Sulfur iOS app. */
@Serializable
data class SoraManifest(
    val sourceName: String,
    val iconUrl: String = "",
    val authorName: String = "",
    val authorIcon: String = "",
    val version: String = "",
    val language: String = "",
    val baseUrl: String = "",
    val streamType: String = "",
    val quality: String = "",
    val searchBaseUrl: String = "",
    val scriptUrl: String,
    val asyncJS: Boolean = false,
    val streamAsyncJS: Boolean = false,
    val softsub: Boolean = false,
    val multiStream: Boolean = false,
    val multiSubs: Boolean = false,
    val type: String = "",
    val novel: Boolean = false,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /** Lenient parser: real-world manifests use strings for booleans, a string author, etc. */
        fun parse(text: String): SoraManifest {
            val root = runCatching { json.parseToJsonElement(text.trim().removePrefix("\uFEFF")) }.getOrNull() as? JsonObject
                ?: throw IllegalArgumentException("Это не JSON-манифест модуля")
            fun str(key: String): String = (root[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            fun bool(key: String): Boolean = (root[key] as? JsonPrimitive)?.let { p ->
                p.booleanOrNull ?: p.contentOrNull?.trim()?.lowercase()?.let { it == "true" || it == "1" || it == "yes" }
            } ?: false
            val author = root["author"]
            val (authorName, authorIcon) = when (author) {
                is JsonObject -> ((author["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()) to ((author["icon"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                is JsonPrimitive -> author.contentOrNull.orEmpty() to ""
                else -> "" to ""
            }
            val name = str("sourceName").ifBlank { str("name") }
            val script = str("scriptUrl")
            require(name.isNotBlank()) { "В манифесте нет поля sourceName" }
            require(script.isNotBlank()) { "В манифесте нет поля scriptUrl" }
            return SoraManifest(
                sourceName = name,
                iconUrl = str("iconUrl"),
                authorName = authorName,
                authorIcon = authorIcon,
                version = str("version"),
                language = str("language"),
                baseUrl = str("baseUrl"),
                streamType = str("streamType"),
                quality = str("quality"),
                searchBaseUrl = str("searchBaseUrl"),
                scriptUrl = script,
                asyncJS = bool("asyncJS"),
                streamAsyncJS = bool("streamAsyncJS"),
                softsub = bool("softsub"),
                multiStream = bool("multiStream"),
                multiSubs = bool("multiSubs"),
                type = str("type"),
                novel = bool("novel"),
            )
        }
    }
}

/** An installed module: the manifest plus where it came from. The script lives in a separate file. */
@Serializable
data class SoraModule(
    val manifestUrl: String,
    val manifest: SoraManifest,
    val addedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val enabled: Boolean = true,
) {
    /** Stable source id derived from the manifest URL (same scheme as Aniyomi: first 8 bytes of MD5). */
    val id: Long get() = idFor(manifestUrl)

    val lang: String get() = soraLanguageCode(manifest.language)

    val displayName: String get() = manifest.sourceName

    companion object {
        fun idFor(manifestUrl: String): Long {
            val bytes = MessageDigest.getInstance("MD5").digest("sora/${manifestUrl.trim()}".toByteArray())
            return (0..7).map { bytes[it].toLong() and 0xff shl 8 * (7 - it) }.reduce(Long::or) and Long.MAX_VALUE
        }
    }
}

/** Maps Sora's free-form language ("Russian (DUB)", "English", "Multi") to the codes used for filtering. */
fun soraLanguageCode(language: String): String {
    val l = language.lowercase()
    return when {
        l.isBlank() || "multi" in l || "all" == l -> "all"
        "рус" in l || l.startsWith("ru") -> "ru"
        "english" in l || l == "en" || l.startsWith("en ") || l.startsWith("en-") -> "en"
        "japan" in l || l.startsWith("ja") -> "ja"
        "ukrain" in l || "укр" in l || l.startsWith("uk") -> "uk"
        "spanish" in l || "español" in l || "espanol" in l || l.startsWith("es") -> "es"
        "portugu" in l || l.startsWith("pt") -> "pt"
        "french" in l || "français" in l || l.startsWith("fr") -> "fr"
        "german" in l || "deutsch" in l || l.startsWith("de") -> "de"
        "italian" in l || l.startsWith("it") -> "it"
        "arabic" in l || l.startsWith("ar") -> "ar"
        "turk" in l || l.startsWith("tr") -> "tr"
        "indonesia" in l || l.startsWith("id") -> "id"
        "hindi" in l || l.startsWith("hi") -> "hi"
        "vietnam" in l || l.startsWith("vi") -> "vi"
        "thai" in l -> "th"
        "polish" in l || l.startsWith("pl") -> "pl"
        "chinese" in l || l.startsWith("zh") -> "zh"
        "korean" in l || l.startsWith("ko") -> "ko"
        else -> "all"
    }
}

data class SoraSearchItem(val title: String, val image: String, val href: String)
data class SoraDetails(val description: String, val aliases: String, val airdate: String)
data class SoraEpisode(val href: String, val number: Double, val title: String)
data class SoraStream(val title: String, val url: String, val headers: Map<String, String>)
data class SoraStreams(val streams: List<SoraStream>, val subtitles: List<String>)

/** Parsers for the values returned by module functions. They accept both JSON strings and plain objects. */
object SoraResults {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Unwraps double-encoded JSON: modules usually return `JSON.stringify(...)`. */
    fun unwrap(element: JsonElement?): JsonElement? {
        var e = element
        repeat(3) {
            val p = e as? JsonPrimitive ?: return e
            if (!p.isString) return e
            val text = p.content.trim()
            if (!(text.startsWith("[") || text.startsWith("{") || text.startsWith("\""))) return e
            e = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return e
        }
        return e
    }

    fun parseElement(raw: String?): JsonElement? =
        if (raw == null) null else unwrap(runCatching { json.parseToJsonElement(raw) }.getOrElse { JsonPrimitive(raw) })

    private fun JsonElement?.text(): String = when (this) {
        null, is JsonNull -> ""
        is JsonPrimitive -> contentOrNull.orEmpty()
        is JsonArray -> joinToString(", ") { it.text() }
        is JsonObject -> toString()
    }

    private fun JsonObject.first(vararg keys: String): String = keys.firstNotNullOfOrNull { k -> this[k]?.text()?.takeIf { it.isNotBlank() } }.orEmpty()

    private fun list(element: JsonElement?): List<JsonElement> = when (val e = unwrap(element)) {
        is JsonArray -> e
        is JsonObject -> listOf(e)
        else -> emptyList()
    }

    fun search(element: JsonElement?): List<SoraSearchItem> = list(element).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val title = o.first("title", "name").trim()
        val href = o.first("href", "url", "link").trim()
        if (title.isEmpty() || href.isEmpty()) return@mapNotNull null
        SoraSearchItem(title, o.first("image", "img", "poster", "thumbnail").trim(), href)
    }.distinctBy { it.href }

    fun details(element: JsonElement?): SoraDetails? {
        val o = list(element).firstOrNull() as? JsonObject ?: return null
        return SoraDetails(
            description = o.first("description", "desc", "synopsis").trim(),
            aliases = o.first("aliases", "alias", "altTitles").trim(),
            airdate = o.first("airdate", "aired", "year", "date").trim(),
        )
    }

    fun episodes(element: JsonElement?): List<SoraEpisode> = list(element).mapIndexedNotNull { index, e ->
        val o = e as? JsonObject ?: return@mapIndexedNotNull null
        val href = o.first("href", "url", "link").trim()
        if (href.isEmpty()) return@mapIndexedNotNull null
        val number = (o["number"] ?: o["episode"] ?: o["num"])?.text()?.replace(',', '.')?.let { n ->
            n.toDoubleOrNull() ?: Regex("""\d+(\.\d+)?""").find(n)?.value?.toDoubleOrNull()
        } ?: (index + 1).toDouble()
        SoraEpisode(href, number, o.first("title", "name").trim())
    }.distinctBy { it.href }

    /** Accepts every stream shape Sora understands: URL string, list of URLs/pairs, `{stream}`, `{streams}` with objects. */
    fun streams(element: JsonElement?): SoraStreams {
        val e = unwrap(element)
        val streams = mutableListOf<SoraStream>()
        val subtitles = mutableListOf<String>()
        fun headersOf(h: JsonElement?): Map<String, String> = (unwrap(h) as? JsonObject)?.mapNotNull { (k, v) ->
            v.text().takeIf { it.isNotBlank() }?.let { k to it }
        }?.toMap().orEmpty()
        fun addObject(o: JsonObject, fallbackTitle: String) {
            val url = o.first("streamUrl", "url", "stream", "file", "src", "link").trim()
            if (url.isEmpty()) return
            streams += SoraStream(o.first("title", "name", "quality", "label").ifBlank { fallbackTitle }, url, headersOf(o["headers"]))
            o["subtitles"]?.let { addSubtitles(it, subtitles) }
        }
        fun addList(items: List<JsonElement>) {
            val strings = items.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            if (strings.size == items.size && strings.isNotEmpty()) {
                // ["SUB", "https://…", "DUB", "https://…"] or plain ["https://…", …]
                val pairs = strings.size % 2 == 0 && strings.chunked(2).all { (t, u) -> !looksLikeUrl(t) && looksLikeUrl(u) }
                if (pairs) {
                    strings.chunked(2).forEach { (t, u) -> streams += SoraStream(t, u, emptyMap()) }
                } else {
                    strings.filter(::looksLikeUrl).forEachIndexed { i, u -> streams += SoraStream("Поток ${i + 1}", u, emptyMap()) }
                }
                return
            }
            items.forEachIndexed { i, item ->
                when (val v = unwrap(item)) {
                    is JsonObject -> addObject(v, "Поток ${i + 1}")
                    is JsonPrimitive -> v.contentOrNull?.trim()?.takeIf(::looksLikeUrl)?.let { streams += SoraStream("Поток ${i + 1}", it, emptyMap()) }
                    else -> Unit
                }
            }
        }
        when (e) {
            is JsonPrimitive -> e.contentOrNull?.trim()?.takeIf(::looksLikeUrl)?.let { streams += SoraStream("Видео", it, emptyMap()) }
            is JsonArray -> addList(e)
            is JsonObject -> {
                val many = unwrap(e["streams"] ?: e["sources"])
                val one = unwrap(e["stream"])
                when {
                    many is JsonArray -> addList(many)
                    many is JsonObject -> addObject(many, "Видео")
                    one is JsonObject -> addObject(one, "Видео")
                    one is JsonPrimitive -> one.contentOrNull?.trim()?.takeIf(::looksLikeUrl)?.let {
                        streams += SoraStream(e.first("title", "quality").ifBlank { "Видео" }, it, headersOf(e["headers"]))
                    }
                    else -> addObject(e, "Видео")
                }
                if (streams.isNotEmpty() && streams.all { it.headers.isEmpty() }) {
                    val shared = headersOf(e["headers"])
                    if (shared.isNotEmpty()) streams.replaceAll { it.copy(headers = shared) }
                }
                e["subtitles"]?.let { addSubtitles(it, subtitles) }
                e["subtitle"]?.let { addSubtitles(it, subtitles) }
            }
            else -> Unit
        }
        return SoraStreams(streams.distinctBy { it.url }, subtitles.distinct())
    }

    private fun addSubtitles(element: JsonElement, out: MutableList<String>) {
        when (val e = unwrap(element)) {
            is JsonPrimitive -> e.contentOrNull?.trim()?.takeIf(::looksLikeUrl)?.let { out += it }
            is JsonArray -> e.forEach { addSubtitles(it, out) }
            is JsonObject -> (e["url"] ?: e["file"] ?: e["src"])?.let { addSubtitles(it, out) }
            else -> Unit
        }
    }

    fun looksLikeUrl(s: String): Boolean = s.startsWith("http://") || s.startsWith("https://") || s.startsWith("//")
}
