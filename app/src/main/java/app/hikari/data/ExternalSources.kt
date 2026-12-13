package app.hikari.data

/** Where the anime page takes the description and genres from (MyAnimeList and AniList have them in English). */
enum class InfoSource(val title: String) {
    SHIKIMORI("Shikimori"),
    MAL("MyAnimeList"),
    ANILIST("AniList"),
}

/** Whose score the anime page shows and «По оценке» sorts by; [AVERAGE] — the mean of the scores the sites have. */
enum class RatingSource(val title: String, val short: String) {
    SHIKIMORI("Shikimori", "Shikimori"),
    MAL("MyAnimeList", "MAL"),
    ANILIST("AniList", "AniList"),
    AVERAGE("Средняя по трём", "средняя"),
}
