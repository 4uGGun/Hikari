package app.hikari.data

import kotlinx.serialization.Serializable

/** The top of the anime page. */
@Serializable
enum class DetailsHeader(val title: String) {
    BANNER("Размытый баннер"),
    SHARP("Чёткий баннер"),
    CENTER("По центру"),
    PLAIN("Без баннера"),
}

/** How the episodes of the anime page look. */
@Serializable
enum class EpisodeStyle(val title: String) {
    ROWS("Списком"),
    COMPACT("Компактно"),
    GRID("Номерами"),
    CARDS("Карточками"),
}

/** What the episodes of the anime page are called. */
@Serializable
enum class EpisodeNames(val title: String, val description: String) {
    /** The Russian title from AnimeLib or AniLibria by number, otherwise «Серия N»: the same whichever source plays it. */
    RUSSIAN("По-русски", "Названия с AnimeLib и AniLibria, где их нет — «Серия N». Одинаково в любом источнике"),

    /** The English title from MyAnimeList (Kitsu) by number, otherwise «Серия N». */
    ENGLISH("По-английски", "Названия с MyAnimeList, где их нет — «Серия N». Одинаково в любом источнике"),
    SOURCE("Как в источнике", "Каждый источник называет серии по-своему"),
}

/** What comes first under the buttons of the anime page. */
@Serializable
enum class DetailsOrder(val title: String) {
    INFO_FIRST("Сначала описание"),
    EPISODES_FIRST("Сначала серии"),
}

/** Where the name of the studio goes on the anime page. */
@Serializable
enum class StudioPlace(val title: String) {
    UNDER_TITLE("Под названием"),
    IN_DESCRIPTION("В описании"),
    HIDDEN("Не показывать"),
}

/** Where «Shikimori», «Поделиться» and «Где смотреть» are on the anime page. */
@Serializable
enum class ActionsPlace(val title: String, val description: String) {
    TOP("Наверху", "Меню «Ещё» рядом с «Назад»"),
    IN_PAGE("Под описанием", "Круглые кнопки, как раньше"),
}

/** Where the floating «Смотреть» of the anime page stands: a pill in the middle or a circle in a corner. */
@Serializable
enum class PlayPlace(val title: String) {
    START("Слева"),
    CENTER("По центру"),
    END("Справа"),
}

/** Where the user's own Shikimori score is on the anime page. */
@Serializable
enum class MyScorePlace(val title: String) {
    STAR("В звёздочке"),
    ROW("Отдельной строкой"),
    HIDDEN("Не показывать"),
}

/** How the cards of «Связанные» look. */
@Serializable
enum class RelatedCards(val title: String) {
    /** The poster with «Сиквел», «OVA», a tick, the name and the progress under it. */
    OWN("Свои"),

    /** The posters of «Главная» («Сетка и карточки»). */
    HOME("Как на главной"),
}

/** A size of the anime page in words. */
data class PageStep(val value: Float, val title: String)

/** What the colours of the cover do to the anime page. */
@Serializable
enum class CoverTint(val title: String, val description: String) {
    OFF("Как в теме", "Страница в цветах темы"),
    ACCENT("Только акцент", "Прогресс и отметки в цвет обложки"),
    FULL("Вся страница", "Фон, карточки и кнопки в цветах обложки"),
}

/**
 * The anime page as the user set it up in «Тема и раскладка → Страница аниме». The default is the page Hikari
 * always had, except the cover colours, which now paint the whole page.
 */
@Serializable
data class DetailsLook(
    val header: DetailsHeader = DetailsHeader.BANNER,
    val episodes: EpisodeStyle = EpisodeStyle.ROWS,
    val order: DetailsOrder = DetailsOrder.INFO_FIRST,
    /** Lines of the description before «Читать полностью»; 0 — the whole text. */
    val descriptionLines: Int = 4,
    val genres: Boolean = true,
    val cover: CoverTint = CoverTint.FULL,
    /** The «Смотреть» button floats at the bottom once the page is scrolled past it. */
    val floatingPlay: Boolean = true,
    /** The poster of the header to its usual size. */
    val posterScale: Float = 1f,
    /** The title of the header to its usual size. */
    val titleScale: Float = 1f,
    /** How much the backdrop of the header is dimmed: 0.6 — bright, 1 — as designed, 1.4 — dark. */
    val bannerDim: Float = 1f,
    /** The score, the kind, the status and the episodes under the title. */
    val headerChips: Boolean = true,
    val studio: StudioPlace = StudioPlace.IN_DESCRIPTION,
    /** «Оценки: Shikimori 8.1 · MAL 8.3» under the description. */
    val scores: Boolean = true,
    /** «Связанные»: the seasons, films and OVA of the franchise in watching order, under the description. */
    val related: Boolean = true,
    /** The cards of «Связанные» and «Похожие». */
    val relatedCards: RelatedCards = RelatedCards.OWN,
    /** «Похожие»: titles like this one, as the users of Shikimori recommend them, under «Связанные». */
    val similar: Boolean = true,
    val actions: ActionsPlace = ActionsPlace.TOP,
    /** Frames of the episodes where the source has them. */
    val episodeThumbs: Boolean = true,
    /** The names of the episodes: the same in every source (Russian or English titles), or as each source gives them. */
    val episodeNames: EpisodeNames = EpisodeNames.RUSSIAN,
    /** The date, the voice-over and «остановились на …» under an episode. */
    val episodeMeta: Boolean = true,
    /** Seen episodes are faded. */
    val dimSeen: Boolean = true,
    /** Numbers in a row of «Номерами». */
    val tileColumns: Int = 5,
    /** Where the floating «Смотреть» stands; it is dragged there right on the page too. */
    val playPlace: PlayPlace = PlayPlace.CENTER,
    /** The own score: in the star by «Смотреть» (a tap opens the score and the list), a line of its own, or none. */
    val myScore: MyScorePlace = MyScorePlace.STAR,
) {
    fun normalized(): DetailsLook = copy(
        descriptionLines = if (descriptionLines <= 0) 0 else descriptionLines.coerceIn(1, 12),
        posterScale = posterScale.takeIf { it.isFinite() }?.coerceIn(0.7f, 1.4f) ?: 1f,
        titleScale = titleScale.takeIf { it.isFinite() }?.coerceIn(0.8f, 1.3f) ?: 1f,
        bannerDim = bannerDim.takeIf { it.isFinite() }?.coerceIn(0.4f, 1.6f) ?: 1f,
        tileColumns = tileColumns.coerceIn(MIN_TILES, MAX_TILES),
    )

    fun encode(): String = ThemeCodes.json.encodeToString(serializer(), normalized())

    companion object {
        val DESCRIPTION_CHOICES = listOf(2 to "Коротко", 4 to "Обычно", 0 to "Целиком")
        val POSTER_SIZES = listOf(PageStep(0.8f, "Меньше"), PageStep(1f, "Обычный"), PageStep(1.2f, "Крупнее"))
        val TITLE_SIZES = listOf(PageStep(0.85f, "Мельче"), PageStep(1f, "Обычное"), PageStep(1.2f, "Крупнее"))
        val BANNER_DIMS = listOf(PageStep(0.55f, "Ярко"), PageStep(1f, "Обычно"), PageStep(1.45f, "Темно"))
        const val MIN_TILES = 4
        const val MAX_TILES = 7

        /**
         * The stored page; nothing stored yet — the default, with the cover colours as the old «Оттенок из обложки»
         * switch said: off stays off, on now paints the whole page.
         */
        fun decode(raw: String?, coverAccent: Boolean?): DetailsLook {
            val stored = raw?.takeIf { it.isNotBlank() }?.let { runCatching { ThemeCodes.json.decodeFromString(serializer(), it) }.getOrNull() }
            return stored?.normalized() ?: DetailsLook(cover = if (coverAccent == false) CoverTint.OFF else CoverTint.FULL)
        }
    }
}
