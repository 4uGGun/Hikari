package app.hikari.sora

import java.net.URLDecoder

/**
 * Links of Sora-compatible apps:
 *  - `sora://module?url=https://…/module.json` — add a module;
 *  - `sora://default_page?url=https://…` — the page of a module library (catalogue).
 * `luna://` and `shirox://` links (used by the same libraries) are understood as well.
 */
object SoraLinks {
    sealed interface Link {
        val url: String
    }

    data class Module(override val url: String) : Link

    data class Library(override val url: String) : Link

    val SCHEMES = setOf("sora", "luna", "shirox")

    private val MODULE_HOSTS = setOf("module", "addmodule", "add-module", "add_module", "install")
    private val LIBRARY_HOSTS = setOf("default_page", "defaultpage", "default-page", "library")

    fun isAppLink(input: String): Boolean = input.trim().substringBefore("://", "").lowercase() in SCHEMES

    fun parse(input: String): Link? {
        val s = input.trim()
        val scheme = s.substringBefore("://", "").lowercase()
        if (scheme !in SCHEMES) return null
        val rest = s.substringAfter("://")
        val host = rest.substringBefore('?').substringBefore('/').lowercase()
        val query = rest.substringAfter('?', "")
        val start = when {
            query.startsWith("url=", ignoreCase = true) -> 4
            else -> query.indexOf("&url=", ignoreCase = true).takeIf { it >= 0 }?.plus(5) ?: return null
        }
        var value = query.substring(start)
        // An encoded value ends at the next parameter; a raw one may contain its own "&" and "?".
        if (value.startsWith("http%3A", ignoreCase = true) || value.startsWith("https%3A", ignoreCase = true)) {
            value = runCatching { URLDecoder.decode(value.substringBefore('&'), "UTF-8") }.getOrNull() ?: return null
        }
        value = value.trim()
        if (!value.startsWith("https://", ignoreCase = true) && !value.startsWith("http://", ignoreCase = true)) return null
        return when (host) {
            in MODULE_HOSTS -> Module(value)
            in LIBRARY_HOSTS -> Library(value)
            else -> null
        }
    }
}
