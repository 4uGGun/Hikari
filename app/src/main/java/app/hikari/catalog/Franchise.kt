package app.hikari.catalog

import app.hikari.catalog.Shikimori.Companion.objOrNull
import app.hikari.catalog.Shikimori.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A title of a franchise. [relation] — what it is to the open title, if Shikimori links them directly. */
data class RelatedAnime(
    val anime: CatalogAnime,
    val relation: String? = null,
    /** The date it started airing, «2023-09-29»; null for announcements without a date. */
    val aired: String? = null,
    /** The title whose page is open. */
    val current: Boolean = false,
) {
    val relationTitle: String? get() = relation?.let(Franchise::relationTitle)
}

/** The franchise of a title from the graph Shikimori gives (`/api/animes/:id/franchise`). */
object Franchise {
    /** Links that make a franchise. Shared characters («character»), «other» and adaptations do not. */
    val RELATIONS = setOf(
        "sequel", "prequel", "side_story", "parent_story", "full_story", "summary",
        "alternative_version", "alternative_setting", "spin_off",
    )

    /**
     * The kind of a node of the franchise graph, which names it as the site does («TV Сериал», «Фильм», «TV Series»)
     * or by its code; null — a name not known here.
     */
    fun nodeKind(label: String?): String? = when (label?.trim()?.lowercase()) {
        "tv сериал", "tv series", "tv", "tv_13", "tv_24", "tv_48" -> "tv"
        "ona" -> "ona"
        "фильм", "movie" -> "movie"
        "ova" -> "ova"
        "спецвыпуск", "special" -> "special"
        "tv спецвыпуск", "tv special", "tv_special" -> "tv_special"
        "клип", "music" -> "music"
        "проморолик", "pv" -> "pv"
        "реклама", "cm" -> "cm"
        else -> null
    }

    /** Music videos, promos and ads are not watched as a part of the story. */
    val SKIPPED_KINDS = setOf("music", "pv", "cm")

    /** The closest titles only: a huge franchise (Gundam, Fate) would not fit in a row anyway. */
    const val MAX_TITLES = 50

    fun relationTitle(relation: String): String = when (relation) {
        "sequel" -> "Продолжение"
        "prequel" -> "Предыстория"
        "side_story" -> "Другая история"
        "parent_story" -> "Основная история"
        "full_story" -> "Полная история"
        "summary" -> "Обобщение"
        "alternative_version" -> "Другая версия"
        "alternative_setting" -> "Другая вселенная"
        "spin_off" -> "Ответвление"
        else -> relation
    }

    /**
     * What a title of the franchise is, for its card: «Сейчас» for the open one; a series — «Приквел» or «Сиквел»
     * (by its place before or after the open title), or its link when it is another version or a spin-off; the rest —
     * «Фильм», «OVA», «ONA», «Спешл».
     */
    fun badge(item: RelatedAnime, before: Boolean): String {
        if (item.current) return "Сейчас"
        when (item.relation) {
            "alternative_version" -> return "Другая версия"
            "alternative_setting" -> return "Другая вселенная"
            "spin_off" -> return "Спин-офф"
            "summary" -> return "Пересказ"
        }
        return when (item.anime.kind) {
            "tv", null -> when (item.relation) {
                "prequel" -> "Приквел"
                "sequel" -> "Сиквел"
                else -> if (before) "Приквел" else "Сиквел"
            }
            "movie" -> "Фильм"
            "ova" -> "OVA"
            "ona" -> "ONA"
            "special" -> "Спешл"
            "tv_special" -> "TV-спешл"
            else -> kindName(item.anime.kind)
        }
    }

    /**
     * The titles of the franchise of [id], the closest first: id → what the title is to [id] (only for direct links;
     * null for the rest and for [id] itself). Null when the answer has no graph.
     */
    fun parse(root: JsonObject, id: Long): Map<Long, String?>? {
        val links = root["links"] as? JsonArray ?: return null
        val edges = HashMap<Long, MutableSet<Long>>()
        val direct = HashMap<Long, String>()
        links.forEach { element ->
            val o = element.objOrNull() ?: return@forEach
            val from = o["source_id"]?.str()?.toLongOrNull() ?: return@forEach
            val to = o["target_id"]?.str()?.toLongOrNull() ?: return@forEach
            val relation = o["relation"]?.str() ?: return@forEach
            if (relation !in RELATIONS) return@forEach
            edges.getOrPut(from) { HashSet() } += to
            edges.getOrPut(to) { HashSet() } += from
            // «source → target: sequel» — the target is the sequel of the source.
            if (from == id) direct[to] = relation
        }
        val result = LinkedHashMap<Long, String?>()
        result[id] = null
        val queue = ArrayDeque(listOf(id))
        while (queue.isNotEmpty() && result.size < MAX_TITLES) {
            val next = queue.removeFirst()
            for (other in edges[next].orEmpty().sorted()) {
                if (other in result) continue
                result[other] = direct[other]
                queue += other
                if (result.size >= MAX_TITLES) break
            }
        }
        return result
    }

    /** In the order they came out; announcements without a date at the end. */
    fun order(items: List<RelatedAnime>): List<RelatedAnime> =
        items.sortedWith(compareBy<RelatedAnime> { it.aired == null }.thenBy { it.aired.orEmpty() }.thenBy { it.anime.id })
}
