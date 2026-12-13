package app.hikari.search

/**
 * Decides which search results from different sources describe the same title.
 *
 * Every title is reduced to one or more normalized keys: lower case, «ё» → «е», Cyrillic transliterated,
 * punctuation, brackets and years dropped, and the season ("2 сезон", "Season 2", "2nd Season", "[ТВ-2]",
 * "II") turned into a common suffix. Titles written as "Русское / Romaji" give a key for every part,
 * so a source that only uses the romaji name still lands in the same group.
 *
 * Pure Kotlin on purpose: it is covered by JVM unit tests.
 */
object TitleMatcher {

    /** One search result of one source. [rank] is its position in that source's result list. */
    data class Hit<T>(val sourceId: Long, val title: String, val item: T, val rank: Int)

    data class Group<T>(
        /** Unique and reasonably stable id, usable as a list key. */
        val id: String,
        val hits: List<Hit<T>>,
    ) {
        val first: Hit<T> get() = hits.first()
        val sourceIds: List<Long> get() = hits.map { it.sourceId }.distinct()
        val sourceCount: Int get() = sourceIds.size
    }

    /**
     * Groups [results] (source id → its results in source order). Sources are expected in priority
     * order: the first source of a group provides its title.
     */
    fun <T> group(
        results: List<Pair<Long, List<T>>>,
        query: String,
        title: (T) -> String,
        id: (T) -> String,
        keyCache: MutableMap<String, Set<String>> = HashMap(),
    ): List<Group<T>> {
        val hits = ArrayList<Hit<T>>()
        val seen = HashSet<String>()
        results.forEach { (sourceId, list) ->
            list.forEachIndexed { index, item ->
                if (seen.add("$sourceId\u0000${id(item)}")) hits += Hit(sourceId, title(item), item, index)
            }
        }
        val parent = IntArray(hits.size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }
        val owner = HashMap<String, Int>()
        val hitKeys = hits.map { h -> keyCache.getOrPut(h.title) { keys(h.title) } }
        hits.indices.forEach { i ->
            hitKeys[i].forEach { k ->
                val j = owner.putIfAbsent(k, i)
                if (j != null) {
                    val a = find(i)
                    val b = find(j)
                    if (a != b) if (a < b) parent[b] = a else parent[a] = b
                }
            }
        }
        val buckets = LinkedHashMap<Int, MutableList<Int>>()
        hits.indices.forEach { buckets.getOrPut(find(it)) { ArrayList() } += it }

        val q = queryKey(query)
        return buckets.values.mapIndexed { order, indices ->
            val list = indices.map { hits[it] }
            val keys = indices.flatMap { hitKeys[it] }.toSet()
            val head = list.first()
            Scored(
                Group("${head.sourceId}:${id(head.item)}", list),
                score = keys.maxOfOrNull { relevance(it, q) } ?: 0,
                bestRank = list.minOf { it.rank },
                order = order,
            )
        }.sortedWith(
            compareByDescending<Scored<T>> { it.score }
                .thenByDescending { it.group.sourceCount }
                .thenBy { it.bestRank }
                .thenBy { it.order },
        ).map { it.group }
    }

    private class Scored<T>(val group: Group<T>, val score: Int, val bestRank: Int, val order: Int)

    /** All keys of a title; empty when nothing meaningful is left after normalization. */
    fun keys(title: String): Set<String> {
        val parts = title.split(ALT_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
        val parsed = (if (parts.size > 1) parts else listOf(title)).mapNotNull(::parse)
        // The season is often written only once: "Магическая битва 2 / Jujutsu Kaisen".
        val shared = parsed.firstNotNullOfOrNull { it.second }
        return parsed.mapTo(LinkedHashSet()) { (base, season) -> withSeason(base, season ?: shared) }
    }

    /** The key of a single name. */
    fun key(name: String): String? = parse(name)?.let { (base, season) -> withSeason(base, season) }

    private fun withSeason(base: String, season: Int?): String = if (season != null && season > 1) "$base#s$season" else base

    /** Normalized name and its season, if any. */
    private fun parse(name: String): Pair<String, Int?>? {
        var s = prepare(name)
        val explicit = season(s)
        SEASON_PATTERNS.forEach { s = it.replace(s, " ") }
        s = BRACKETS.replace(s, " ")
        s = YEAR.replace(s, " ")
        s = s.replace("&", " and ")
        val tokens = NON_WORD.split(s).filter { it.isNotEmpty() }.map(::transliterate).toMutableList()
        var trailing: Int? = null
        if (tokens.size > 1) {
            val last = tokens.last()
            val previous = tokens[tokens.size - 2]
            when {
                last in ROMAN -> trailing = ROMAN.getValue(last)
                last.length == 1 && last[0] in '1'..'9' && previous !in NUMBERED_WORDS -> trailing = last[0] - '0'
            }
            if (trailing != null) tokens.removeAt(tokens.lastIndex)
        }
        tokens.removeAll { it in STOP_WORDS }
        if (tokens.firstOrNull() == "the" && tokens.size > 1) tokens.removeAt(0)
        val base = tokens.joinToString("")
        if (base.length < 2) return null
        return base to (explicit ?: trailing)
    }

    /** Normalized query used to rank groups: same rules as titles, without the season. */
    fun queryKey(query: String): String = key(query)?.substringBefore('#') ?: ""

    private fun relevance(key: String, query: String): Int {
        if (query.isEmpty()) return 0
        val base = key.substringBefore('#')
        return when {
            base == query -> 3
            base.startsWith(query) -> 2
            query in base -> 1
            else -> 0
        }
    }

    private fun prepare(s: String): String = s.lowercase()
        .replace('ё', 'е')
        .replace('×', 'x')
        .replace("’", "")
        .replace("'", "")
        .replace("`", "")

    private fun season(s: String): Int? {
        for (p in SEASON_PATTERNS) {
            val m = p.find(s) ?: continue
            val g = m.groupValues[1]
            g.toIntOrNull()?.let { return it }
            ORDINALS.entries.firstOrNull { g.startsWith(it.key) }?.let { return it.value }
        }
        return null
    }

    private fun transliterate(token: String): String {
        if (token.none { it in '\u0400'..'\u04FF' }) return token
        val sb = StringBuilder(token.length + 4)
        token.forEach { ch -> sb.append(TRANSLIT[ch] ?: ch.toString()) }
        return sb.toString()
    }

    private val ALT_SEPARATOR = Regex("""\s+[/|]\s+""")
    // Android compiles patterns with ICU, which (unlike the JVM) rejects unescaped "]" and "}" outside
    // a character class. Keep every literal bracket escaped; RegexCompatTest checks this with ICU.
    private val BRACKETS = Regex("""\[[^\]]*\]|\([^)]*\)|\{[^}]*\}|【[^】]*】|「[^」]*」""")
    private val YEAR = Regex("""(?<![\p{L}\p{N}])(?:19[5-9]\d|20[0-4]\d)(?![\p{L}\p{N}])""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")

    private const val RU_ORDINAL = "(перв|втор|трет|четверт|пят|шест|седьм|восьм|девят|десят)"
    private const val EN_ORDINAL = "(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)"

    private val SEASON_PATTERNS = listOf(
        Regex("""(?<![\p{L}\p{N}])(\d{1,2})\s*(?:-?(?:й|ый|ой|ий))?\s*сезон\p{L}*"""),
        Regex("""(?<![\p{L}])сезон\p{L}*\s*(\d{1,2})(?!\d)"""),
        Regex("""(?<![\p{L}])$RU_ORDINAL\p{L}*\s+сезон\p{L}*"""),
        Regex("""(?<![\p{L}\p{N}])(\d{1,2})\s*(?:st|nd|rd|th)\s+season"""),
        Regex("""(?<![\p{L}])season\s*(\d{1,2})(?!\d)"""),
        Regex("""(?<![\p{L}])$EN_ORDINAL\s+season"""),
        Regex("""(?<![\p{L}])(?:тв|tv)\s*-?\s*(\d{1,2})(?!\d)"""),
        Regex("""(?<![\p{L}\p{N}])s(\d{1,2})(?![\p{L}\p{N}])"""),
    )

    private val ORDINALS = mapOf(
        "перв" to 1, "втор" to 2, "трет" to 3, "четверт" to 4, "пят" to 5,
        "шест" to 6, "седьм" to 7, "восьм" to 8, "девят" to 9, "десят" to 10,
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5,
        "sixth" to 6, "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10,
    )

    /** "v" and "x" are left alone: they are too often part of a name. */
    private val ROMAN = mapOf("ii" to 2, "iii" to 3, "iv" to 4, "vi" to 6, "vii" to 7, "viii" to 8, "ix" to 9)

    /** A trailing digit after these words is a part/number, not a season. */
    private val NUMBERED_WORDS = setOf(
        "no", "part", "chast", "cour", "vol", "tom", "film", "movie", "ova", "ona", "episode", "epizod",
        "seriya", "fase", "phase", "arc", "number", "nomer",
    )

    private val STOP_WORDS = setOf("tv", "serial", "anime", "season", "sezon")

    private val TRANSLIT: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch",
        'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g", 'ў' to "u",
    )
}
