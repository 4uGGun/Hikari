package app.hikari

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.Shikimori
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.LibraryItem
import app.hikari.ui.home.ContinueItem
import eu.kanade.tachiyomi.animesource.model.SAnime

object Samples {
    private const val DAY = 86_400_000L
    private const val NOW = 1_762_300_000_000L

    val titles = listOf(
        "Провожающая в последний путь Фрирен",
        "Поднятие уровня в одиночку",
        "Магическая битва",
        "Дандадан",
        "Монолог фармацевта",
        "Семья шпиона",
        "Человек-бензопила",
        "Звёздное дитя",
        "Синяя тюрьма",
        "Ванпанчмен",
        "Атака титанов",
        "Твоё имя",
    )

    private val genres = listOf(
        "Фэнтези, Приключения, Драма",
        "Экшен, Фэнтези",
        "Экшен, Сверхъестественное, Школа",
        "Комедия, Сверхъестественное",
        "Мистика, Драма, Исторический",
        "Комедия, Экшен",
    )

    fun anime(i: Int, favorite: Boolean = true) = AnimeEntity(
        id = i + 1L,
        source = 1L,
        url = "/anime/$i",
        title = titles[i % titles.size],
        thumbnailUrl = "https://img.example/poster/$i.jpg",
        description = if (i == 0) {
            "Эльфийка-волшебница Фрирен вместе с героем Химмелем победила Короля демонов. " +
                "Спустя полвека она понимает, как мало знала о своих спутниках, и отправляется в новое " +
                "путешествие — чтобы понять людей и найти место, где покоятся души."
        } else {
            "Описание тайтла."
        },
        genre = genres[i % genres.size],
        author = "Madhouse",
        status = if (i % 3 == 0) SAnime.ONGOING else SAnime.COMPLETED,
        favorite = favorite,
        initialized = true,
        dateAdded = NOW - i * DAY,
    )

    fun library(): List<LibraryItem> {
        val unseen = listOf(8, 3, 0, 1, 12, 0, 2, 0, 5, 0, 0, 1)
        return (0 until 12).map { i ->
            LibraryItem(anime(i), unseen = unseen[i], total = 12 + i % 4 * 6, lastWatched = NOW - i * DAY)
        }
    }

    fun continueItems(): List<ContinueItem> = listOf(
        ContinueItem(1, 5, titles[0], "Серия 5 · Призраки умерших", "https://img.example/poster/0.jpg", 1, 0.32f, 7 * 60_000L + 42_000, 24 * 60_000L, false),
        ContinueItem(2, 105, titles[1], "Серия 9", "https://img.example/poster/1.jpg", 1, 0.74f, 17 * 60_000L, 24 * 60_000L, false),
        ContinueItem(4, 304, titles[3], "Серия 4", "https://img.example/poster/3.jpg", 1, 0f, 0, 0, true),
        ContinueItem(5, 401, titles[4], "Серия 13", "https://img.example/poster/4.jpg", 1, 0.12f, 3 * 60_000L, 24 * 60_000L, false),
    )

    private val episodeNames = listOf(
        "Конец путешествия",
        "Не обязательно быть магией",
        "Магия, убивающая людей",
        "Земля, где покоятся души",
        "Призраки умерших",
        "Деревня героя",
        "Словно сказка",
        "Фрирен-погубительница",
        "Аура Гильотина",
        "Сильный маг",
        "Зима в северных землях",
        "Настоящий герой",
    )

    fun episodes(animeId: Long = 1): List<EpisodeEntity> = (1..12).map { n ->
        EpisodeEntity(
            id = n.toLong(),
            animeId = animeId,
            url = "/ep/$n",
            name = "Серия $n · ${episodeNames[n - 1]}",
            episodeNumber = n.toFloat(),
            dateUpload = NOW - (12 - n) * 7 * DAY,
            scanlator = if (n % 2 == 0) "Озвучка: Студия Тишина" else "Субтитры",
            filler = n == 7,
            sourceOrder = 12 - n,
            seen = n <= 4,
            lastPositionMs = if (n == 5) 7 * 60_000L + 42_000 else 0,
            durationMs = if (n <= 5) 24 * 60_000L else 0,
            lastWatchedAt = if (n <= 5) NOW - (5 - n) * DAY else 0,
        )
    }

    private val romaji = listOf(
        "Sousou no Frieren", "Ore dake Level Up na Ken", "Jujutsu Kaisen", "Dandadan", "Kusuriya no Hitorigoto",
        "Spy x Family", "Chainsaw Man", "Oshi no Ko", "Blue Lock", "One Punch Man", "Shingeki no Kyojin", "Kimi no Na wa.",
    )

    fun catalog(i: Int): CatalogAnime {
        val n = i % titles.size
        val movie = n == 11
        return CatalogAnime(
            id = 52991L + i,
            name = romaji[n],
            russian = titles[n],
            english = if (n == 0) "Frieren: Beyond Journey's End" else null,
            kind = if (movie) "movie" else "tv",
            score = listOf(9.3, 8.2, 8.6, 8.5, 8.9, 8.4, 8.5, 8.6, 8.0, 8.5, 8.5, 8.9)[n],
            status = if (i % 3 == 0) "ongoing" else "released",
            episodes = if (movie) 1 else listOf(28, 12, 24, 12, 24, 25, 12, 11, 24, 12, 25, 1)[n],
            episodesAired = if (i % 3 == 0) 9 else 0,
            year = 2016 + (n * 7) % 10,
            nextEpisodeAt = if (i % 3 == 0) "2025-11-07T18:00:00.000+03:00" else null,
            poster = "https://img.example/poster/$n.jpg",
            genres = genres[n % genres.size].split(", "),
            studios = listOf("Madhouse"),
            description = if (n == 0) {
                "Эльфийка-волшебница Фрирен вместе с героем Химмелем победила Короля демонов. " +
                    "Спустя полвека она понимает, как мало знала о своих спутниках, и отправляется в новое " +
                    "путешествие — чтобы понять людей и найти место, где покоятся души."
            } else {
                "Описание тайтла."
            },
            duration = 24,
        )
    }

    fun catalogFeed(): List<CatalogAnime> = (0 until 12).map(::catalog)

    /** The library row of a Shikimori title. */
    fun catalogEntity(i: Int, favorite: Boolean = true): AnimeEntity {
        val c = catalog(i)
        return AnimeEntity(
            id = 100L + i,
            source = Shikimori.SOURCE_ID,
            url = c.url,
            title = c.title,
            thumbnailUrl = c.poster,
            description = c.description,
            genre = c.genres.joinToString(", "),
            author = c.studios.joinToString(", "),
            status = c.sAnimeStatus,
            favorite = favorite,
            initialized = true,
            dateAdded = NOW,
            linkedAnimeId = i + 1L,
        )
    }

    fun sAnime(i: Int): SAnime = SAnime.create().apply {
        url = "/s/$i"
        title = titles[i % titles.size]
        thumbnail_url = "https://img.example/poster/${i % titles.size}.jpg"
    }
}
