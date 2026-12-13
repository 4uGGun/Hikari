package app.hikari.extension

import app.hikari.sora.SoraLinks
import java.net.URLDecoder

/**
 * One field for every link that adds sources: Aniyomi extension repositories, Sora modules and Sora module
 * libraries. The kind is guessed from the link itself; when it is only a guess ([Link.sure] is false) the
 * other kinds are tried ([Link.fallbacks]) if the first one fails.
 */
object SourceLinks {
    enum class Kind { Repo, Module, Library }

    data class Link(val kind: Kind, val url: String, val sure: Boolean, val others: List<Kind> = emptyList()) {
        /** What to try, in order, if [kind] fails — for links that could be several things. */
        val fallbacks: List<Kind> get() = if (sure) emptyList() else others
    }

    private val LINK = Regex("""(?:https?|sora|luna|shirox|hikari|aniyomi|tachiyomi)://\S+""", RegexOption.IGNORE_CASE)
    private val TRAILING = charArrayOf('"', '\'', '>', ')', ']', ',', '.', ';')
    private val REPO_FILES = listOf("/index.min.json", "/index.json", "/repo.json")
    private val LIST_FILE = Regex("""^(modules|library|catalog|catalogue|sora[-_]?modules)[^/]*\.json$""")

    /** Splits pasted text into links: several lines, spaces, quotes or a message with links in it. */
    fun split(text: String): List<String> {
        val found = LINK.findAll(text).map { it.value.trimEnd(*TRAILING) }.filter { it.isNotEmpty() }.distinct().toList()
        if (found.isNotEmpty()) return found
        // A bare domain like "example.github.io/repo".
        return text.split(Regex("""\s+""")).map { it.trim().trim('"', '\'', '<', '>').trimEnd(*TRAILING) }
            .filter { it.contains('.') }
            .distinct()
    }

    fun classify(input: String): Link? {
        val s = input.trim()
        if (s.isEmpty()) return null
        val scheme = s.substringBefore("://", "").lowercase()
        if (scheme in SoraLinks.SCHEMES) {
            return when (val link = SoraLinks.parse(s)) {
                is SoraLinks.Module -> Link(Kind.Module, link.url, sure = true)
                is SoraLinks.Library -> Link(Kind.Library, link.url, sure = true)
                null -> null
            }
        }
        if (scheme == "hikari" || scheme == "aniyomi" || scheme == "tachiyomi") {
            val query = s.substringAfter('?', "")
            val raw = query.split('&').firstOrNull { it.startsWith("url=", ignoreCase = true) }?.substring(4) ?: return null
            val url = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim()
            return if (url.isBlank()) null else Link(Kind.Repo, url, sure = true)
        }
        if (scheme.isNotEmpty() && scheme != "http" && scheme != "https") return null
        val path = s.substringAfter("://").substringBefore('?').substringBefore('#').lowercase().trimEnd('/')
        if (!path.contains('.')) return null
        val file = path.substringAfterLast('/')
        return when {
            REPO_FILES.any { path.endsWith(it) } -> Link(Kind.Repo, s, sure = true)
            // A list of Sora modules: modules.json, library.json…
            path.endsWith(".json") && LIST_FILE.containsMatchIn(file) -> Link(Kind.Library, s, sure = false, others = listOf(Kind.Module, Kind.Repo))
            // Sora manifests are JSON files with any name.
            path.endsWith(".json") -> Link(Kind.Module, s, sure = false, others = listOf(Kind.Library, Kind.Repo))
            // A repository root ("…/repo") without the index file, or the page of a module library.
            else -> Link(Kind.Repo, s, sure = false, others = listOf(Kind.Library, Kind.Module))
        }
    }
}
