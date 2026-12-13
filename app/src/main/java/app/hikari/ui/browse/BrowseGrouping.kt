package app.hikari.ui.browse

import app.hikari.data.AddonsSort
import app.hikari.data.SourcesSort
import app.hikari.extension.AvailableExtension
import app.hikari.sora.soraLanguageCode
import app.hikari.util.languageName

/** Keys of the foldable groups of the «Источники» screen; folded ones are saved in the settings. */
object GroupKeys {
    const val INSTALLED = "a:installed"
    fun sourceLang(lang: String) = "s:lang:$lang"
    fun sourceRepo(name: String) = "s:repo:$name"
    fun addonRepo(url: String) = "a:repo:$url"
    fun moduleRepo(url: String) = "a:sora:$url"
    fun addonLang(lang: String) = "a:lang:$lang"
}

/** One language code for grouping and the flag filter: "RU" → "ru", "" and "other" → "all". */
fun langKey(lang: String): String = when (val l = lang.trim().lowercase()) {
    "", "other", "multi", "mul" -> "all"
    else -> l
}

/** Russian first, then multi-language, English, Japanese, the rest by name. */
val languageOrder: Comparator<String> = compareBy<String>({ it != "ru" }, { it != "all" }, { it != "en" }, { it != "ja" }, { languageName(it) })

/** A chip of the flag filter: a language and how many entries it has. */
data class LangChip(val lang: String, val count: Int)

fun langChips(langs: List<String>): List<LangChip> =
    langs.map(::langKey).groupingBy { it }.eachCount()
        .map { (lang, count) -> LangChip(lang, count) }
        .sortedWith(compareBy(languageOrder) { it.lang })

/** Entries of [filter]'s language only; everything when no language is chosen. */
fun langMatches(lang: String, filter: String?): Boolean = filter == null || langKey(lang) == filter

/** A group of «Мои источники»; [key] is null for groups that cannot be folded. */
data class SourceSection(
    val key: String?,
    val title: String,
    val items: List<SourceItem>,
    /** Language of a language group: its flag is shown. */
    val lang: String? = null,
)

private val byName = compareBy<SourceItem> { it.name.lowercase() }

fun sourceSections(items: List<SourceItem>, sort: SourcesSort, filter: String?): List<SourceSection> {
    val shown = items.filter { langMatches(it.lang, filter) }.sortedWith(byName)
    if (shown.isEmpty()) return emptyList()
    return when (sort) {
        SourcesSort.LANGUAGE -> shown.groupBy { langKey(it.lang) }.toList()
            .sortedWith(compareBy(languageOrder) { it.first })
            .map { (lang, list) -> SourceSection(GroupKeys.sourceLang(lang), languageName(lang), list, lang) }
        SourcesSort.REPO -> shown.groupBy { it.repo.ifBlank { NO_REPO } }.toList()
            .sortedWith(compareBy({ it.first == NO_REPO }, { it.first.lowercase() }))
            .map { (repo, list) -> SourceSection(GroupKeys.sourceRepo(repo), repo, list) }
        SourcesSort.NAME -> listOf(SourceSection(null, "Все источники", shown))
        SourcesSort.RECENT -> {
            val (recent, rest) = shown.partition { it.openedAt > 0 }
            listOfNotNull(
                recent.takeIf { it.isNotEmpty() }?.let { list -> SourceSection(null, "Недавно открытые", list.sortedByDescending { it.openedAt }) },
                rest.takeIf { it.isNotEmpty() }?.let { SourceSection(null, if (recent.isEmpty()) "Ещё не открывали" else "Остальные", it) },
            )
        }
    }
}

const val NO_REPO = "Без репозитория"

/** Something that can be installed: an Aniyomi extension or a module of a Sora library. */
sealed interface AddonEntry {
    val name: String
    val lang: String
    val key: String

    data class Ext(val e: AvailableExtension) : AddonEntry {
        override val name: String get() = e.name
        override val lang: String get() = langKey(e.lang)
        override val key: String get() = "a_" + e.pkgName
    }

    data class Mod(val m: RepoModuleItem, val repoUrl: String) : AddonEntry {
        override val name: String get() = m.entry.name
        override val lang: String get() = soraLanguageCode(m.entry.language)
        override val key: String get() = "sr_${repoUrl}_${m.entry.manifestUrl}"
    }
}

/** A group of what can be installed. */
data class AddonSection(
    val key: String,
    val title: String,
    val items: List<AddonEntry>,
    /** "Расширения Aniyomi", "Модули Sora". */
    val kind: String? = null,
    val lang: String? = null,
    /** The Sora library whose odd modules (manga, closed by the author) can be shown on request. */
    val moduleRepo: ModuleRepoSection? = null,
)

fun addonSections(
    available: List<AvailableExtension>,
    repos: List<ModuleRepoSection>,
    sort: AddonsSort,
    filter: String?,
): List<AddonSection> {
    val order = compareBy<AddonEntry> { it.name.lowercase() }
    val exts = available.map { AddonEntry.Ext(it) }.filter { langMatches(it.lang, filter) }
    val mods = repos.flatMap { r -> r.modules.map { AddonEntry.Mod(it, r.url) } }.filter { langMatches(it.lang, filter) }
    return when (sort) {
        AddonsSort.REPO -> {
            val extGroups = exts.groupBy { it.e.repoUrl }.map { (url, list) ->
                AddonSection(GroupKeys.addonRepo(url), list.first().e.repoName.ifBlank { url }, list.sortedWith(order), kind = "Расширения")
            }.sortedBy { it.title.lowercase() }
            val modGroups = repos.map { r ->
                AddonSection(
                    GroupKeys.moduleRepo(r.url),
                    r.name,
                    mods.filter { it.repoUrl == r.url }.sortedWith(order),
                    kind = "Модули Sora",
                    moduleRepo = r,
                )
            }
            extGroups + modGroups
        }
        AddonsSort.LANGUAGE -> (exts + mods).groupBy { it.lang }.toList()
            .sortedWith(compareBy(languageOrder) { it.first })
            .map { (lang, list) -> AddonSection(GroupKeys.addonLang(lang), languageName(lang), list.sortedWith(order), lang = lang) }
        AddonsSort.NAME -> (exts + mods).takeIf { it.isNotEmpty() }
            ?.let { listOf(AddonSection("a:all", "Можно установить", it.sortedWith(order))) }
            .orEmpty()
    }
}

/** [full] with the ids of [moved] (a part of it, e.g. one language) put on their places in [moved]'s order. */
fun <T> mergeOrder(full: List<T>, moved: List<T>): List<T> {
    val part = moved.toSet()
    val next = moved.iterator()
    return full.map { id -> if (id in part && next.hasNext()) next.next() else id }
}
