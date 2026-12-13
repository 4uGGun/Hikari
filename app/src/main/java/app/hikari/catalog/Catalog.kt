package app.hikari.catalog

import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.serialization.Serializable

/**
 * An anime of the Shikimori catalogue. Shikimori only knows *about* anime: the episodes always come
 * from a source (extension or Sora module) that the user picks on the anime page.
 */
data class CatalogAnime(
    val id: Long,
    /** Romaji name. */
    val name: String,
    val russian: String? = null,
    val licenseNameRu: String? = null,
    val english: String? = null,
    val japanese: String? = null,
    val synonyms: List<String> = emptyList(),
    /** tv, movie, ova, ona, special, tv_special, music, pv, cm */
    val kind: String? = null,
    val score: Double = 0.0,
    /** anons, ongoing, released */
    val status: String? = null,
    val episodes: Int = 0,
    val episodesAired: Int = 0,
    val year: Int? = null,
    /** The day the first episode came out («2023-09-29»); null — not known to the day. */
    val airedOn: String? = null,
    val season: String? = null,
    /** ISO date-time of the next episode, for ongoings. */
    val nextEpisodeAt: String? = null,
    val poster: String? = null,
    val posterLarge: String? = null,
    val genres: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val description: String? = null,
    val duration: Int? = null,
    /** The titles Shikimori links to this one; null — not asked for (only «Одиночный фильм» needs them). */
    val related: List<CatalogRelation>? = null,
    /** The franchise on Shikimori («gintama»); null — none, or not asked for. */
    val franchise: String? = null,
) {
    val title: String get() = russian?.takeIf { it.isNotBlank() } ?: name

    /** The original name shown under the Russian one (when they differ). */
    val originalTitle: String? get() = name.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }

    /** Every name the title is known by — used to find it in the user's sources. */
    val allNames: List<String>
        get() = (listOf(russian, licenseNameRu, name, english, japanese) + synonyms)
            .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()

    val kindTitle: String? get() = kind?.let(::kindName)

    val statusTitle: String?
        get() = when (status) {
            "ongoing" -> "Онгоинг"
            "anons" -> "Анонс"
            "released" -> "Вышло"
            else -> null
        }

    /** "Сериал · 2023", "Фильм · 2016". */
    val kindAndYear: String? get() = listOfNotNull(kindTitle, year?.toString()).joinToString(" · ").ifEmpty { null }

    /** "12 эп.", "5 из 12 эп.", "1180 эп." */
    val episodesText: String?
        get() = when {
            status == "ongoing" && episodesAired > 0 && episodes > 0 -> "$episodesAired из $episodes эп."
            status == "ongoing" && episodesAired > 0 -> "$episodesAired эп."
            episodes > 0 -> "$episodes эп."
            else -> null
        }

    val scoreText: String? get() = score.takeIf { it > 0.0 }?.let { String.format(java.util.Locale.US, "%.1f", it) }

    val url: String get() = Shikimori.animeUrl(id)

    /**
     * No TV series among the titles linked to this film directly (OVA, specials, other films are fine). Null — [related]
     * was not loaded. Only a first check: a series further in the franchise is found by [Shikimori.standaloneMovies].
     */
    val standaloneMovie: Boolean?
        get() = related?.let { list -> kind == "movie" && list.none { it.isSeries } }

    fun toSAnime(): SAnime = SAnime.create().also {
        it.url = url
        it.title = title
        it.thumbnail_url = posterLarge ?: poster
        it.description = description
        it.genre = genres.joinToString(", ").ifEmpty { null }
        it.author = studios.joinToString(", ").ifEmpty { null }
        it.status = sAnimeStatus
    }

    val sAnimeStatus: Int
        get() = when (status) {
            "ongoing" -> SAnime.ONGOING
            "released" -> SAnime.COMPLETED
            else -> SAnime.UNKNOWN
        }
}

/** A title linked to a catalogue entry: how ([relation] — sequel, side_story…), its kind and episodes. */
data class CatalogRelation(val relation: String, val kind: String?, val episodes: Int = 0) {
    /**
     * A series of the franchise: a TV one, or an ONA of more than one episode. Titles that only share characters
     * (and «other» links — adverts, clips) are not «Связанные» and do not count.
     */
    val isSeries: Boolean
        get() = relation in Franchise.RELATIONS && when (kind) {
            "tv", "tv_13", "tv_24", "tv_48" -> true
            "ona" -> episodes != 1
            else -> false
        }
}

data class CatalogPage(val items: List<CatalogAnime>, val hasNext: Boolean)

fun kindName(kind: String): String = when (kind) {
    "tv" -> "Сериал"
    "movie" -> "Фильм"
    "ova" -> "OVA"
    "ona" -> "ONA"
    "special" -> "Спецвыпуск"
    "tv_special" -> "TV-спецвыпуск"
    "music" -> "Клип"
    "pv" -> "Проморолик"
    "cm" -> "Реклама"
    else -> kind.uppercase()
}
