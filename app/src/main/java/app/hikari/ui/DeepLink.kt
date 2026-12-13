package app.hikari.ui

import app.hikari.sora.SoraLinks

/** Links Hikari opens: extension repositories, Sora modules and Sora module libraries. */
sealed interface DeepLink {
    data class Repo(val url: String) : DeepLink
    data class Module(val url: String) : DeepLink
    data class Library(val url: String) : DeepLink

    /** A «Новые серии» notification: opens «Уведомления». */
    data object Updates : DeepLink

    /** The answer of the Shikimori login page: hikari://oauth?code=…&state=… or ?error=… */
    data class ShikimoriLogin(val code: String?, val state: String?, val error: String?) : DeepLink

    /** A theme shared from Hikari: hikari://theme?d=… ([link] is the whole link, the code is read by ThemeCodes). */
    data class Theme(val link: String) : DeepLink

    /** App shortcuts and the widget: hikari://open/search, …/library, …/history, …/stats. */
    data class Open(val screen: String) : DeepLink

    /** hikari://anime/<id>: the page of a title of the database (the widget). */
    data class Anime(val id: Long) : DeepLink

    /** hikari://continue[/<id>]: the next episode of the title — of the last watched one without an id. */
    data class Continue(val id: Long?) : DeepLink

    companion object {
        /**
         * hikari://add-repo?url=… and aniyomi://add-repo?url=… (the repo url is read by the caller with Android's
         * query parser), sora://module?url=…, sora://default_page?url=…, hikari://theme?d=….
         */
        fun parse(link: String, repoUrl: () -> String?): DeepLink? {
            val scheme = link.substringBefore("://", "").lowercase()
            val host = link.substringAfter("://", "").substringBefore('?').substringBefore('/').lowercase()
            if ((scheme == "hikari" || scheme == "aniyomi") && host == "add-repo") {
                return repoUrl()?.takeIf { it.isNotBlank() }?.let(::Repo)
            }
            if (scheme == "hikari" && host == "oauth") {
                val error = queryParam(link, "error_description") ?: queryParam(link, "error")
                return ShikimoriLogin(queryParam(link, "code"), queryParam(link, "state"), error)
            }
            if (scheme == "hikari" && host == "theme") return Theme(link)
            // Only from inside the app: the manifest doesn't let other apps open these hosts.
            if (scheme == "hikari" && host == "open") return pathSegment(link)?.lowercase()?.takeIf { it in SCREENS }?.let(::Open)
            if (scheme == "hikari" && host == "anime") return pathSegment(link)?.toLongOrNull()?.takeIf { it > 0 }?.let(::Anime)
            if (scheme == "hikari" && host == "continue") return Continue(pathSegment(link)?.toLongOrNull()?.takeIf { it > 0 })
            return when (val s = SoraLinks.parse(link)) {
                is SoraLinks.Module -> Module(s.url)
                is SoraLinks.Library -> Library(s.url)
                null -> null
            }
        }

        const val SCREEN_SEARCH = "search"
        const val SCREEN_LIBRARY = "library"
        const val SCREEN_HISTORY = "history"
        const val SCREEN_STATS = "stats"
        private val SCREENS = setOf(SCREEN_SEARCH, SCREEN_LIBRARY, SCREEN_HISTORY, SCREEN_STATS)

        fun openLink(screen: String): String = "hikari://open/$screen"
        fun animeLink(id: Long): String = "hikari://anime/$id"
        fun continueLink(id: Long?): String = if (id == null) "hikari://continue" else "hikari://continue/$id"

        /** The first path segment: «search» of hikari://open/search. */
        private fun pathSegment(link: String): String? =
            link.substringAfter("://", "").substringBefore('?').substringBefore('#')
                .substringAfter('/', "").substringBefore('/').takeIf { it.isNotBlank() }

        internal fun queryParam(link: String, name: String): String? =
            link.substringAfter('?', "").substringBefore('#').split('&')
                .firstOrNull { it.substringBefore('=') == name }
                ?.substringAfter('=', "")
                ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                ?.takeIf { it.isNotBlank() }
    }
}
