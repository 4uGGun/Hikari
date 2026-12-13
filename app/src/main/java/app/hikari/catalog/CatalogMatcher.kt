package app.hikari.catalog

import app.hikari.search.TitleMatcher

/**
 * Finds a catalogue title among the search results of a source: a result matches when one of its
 * normalized title keys equals a key of any name of the title (Russian, romaji, English, synonyms…).
 * Pure Kotlin, covered by JVM tests.
 */
object CatalogMatcher {

    data class Names(
        val russian: List<String>,
        val latin: List<String>,
        val other: List<String> = emptyList(),
    ) {
        val all: List<String> get() = (russian + latin + other).distinct()

        companion object {
            fun of(anime: CatalogAnime) = Names(
                russian = listOfNotNull(anime.russian, anime.licenseNameRu).distinct(),
                latin = listOfNotNull(anime.name.takeIf { it.isNotBlank() }, anime.english).distinct(),
                other = (listOfNotNull(anime.japanese) + anime.synonyms).distinct(),
            )

            /** Without catalogue data (offline): the stored title, split at "Русское / Romaji". */
            fun ofTitle(title: String): Names {
                val parts = title.split(" / ", " | ").map { it.trim() }.filter { it.isNotEmpty() }
                val (ru, latin) = parts.partition { p -> p.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' } }
                return Names(ru.ifEmpty { if (latin.isEmpty()) listOf(title) else emptyList() }, latin)
            }
        }
    }

    fun keys(names: Names): Set<String> = names.all.flatMapTo(LinkedHashSet()) { TitleMatcher.keys(it) }

    fun matches(title: String, keys: Set<String>, cache: MutableMap<String, Set<String>>? = null): Boolean {
        val own = cache?.getOrPut(title) { TitleMatcher.keys(title) } ?: TitleMatcher.keys(title)
        return own.any { it in keys }
    }

    /**
     * What to type into the search of a source, best first.
     *
     * Russian sources: the Russian name, the romaji name, the name without its season number
     * (sites often name seasons differently, the matcher still tells them apart), then the
     * English name. Other sources: romaji/English first. Every query is matched against all
     * names of the title (Russian, romaji, English, Japanese and synonyms).
     */
    fun queries(lang: String, names: Names, max: Int = 4): List<String> {
        fun clean(list: List<String>) = list.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        val russian = clean(names.russian)
        val latin = clean(names.latin)
        val russianFirst = lang.lowercase().let { it.startsWith("ru") || it == "uk" || it == "be" || it == "kk" }
        val primary = if (russianFirst) {
            clean(listOfNotNull(russian.firstOrNull(), latin.firstOrNull()).ifEmpty { russian + latin })
        } else {
            clean(latin + russian).take(2)
        }
        val base = primary.firstOrNull()?.let(::withoutSeason)?.takeIf { b -> b.length >= 2 && primary.none { it.equals(b, true) } }
        val rest = if (russianFirst) latin.drop(1) + russian.drop(1) else emptyList()
        return clean(primary + listOfNotNull(base) + rest).take(max)
    }

    private val SEASON_SUFFIX = Regex(
        """(?:^|[\s:.,\-]+)(?:\d+(?:st|nd|rd|th)?\s*(?:season|сезон)|(?:season|сезон)\s*\d+|(?:part|часть)\s*\d+|\d+|(?-i:[IVX]{1,4}))\s*$""",
        RegexOption.IGNORE_CASE,
    )

    internal fun withoutSeason(name: String): String = SEASON_SUFFIX.replace(name.trim(), "").trim().trimEnd(':', '.', ',', '-').trim()
}
