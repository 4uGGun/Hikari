package app.hikari.catalog

import app.hikari.data.LibraryKeys
import app.hikari.data.LibraryMarks
import kotlinx.serialization.Serializable
import java.util.Calendar

enum class CatalogListing(val title: String) {
    ONGOING("Онгоинги"),
    POPULAR("Популярное"),
    TOP("Лучшие"),
    ANNOUNCED("Анонсы"),
}

/** The one kind of filters saved before 1.10 (now [CatalogFilter.kinds]); kept so they still load. */
enum class CatalogKind(val title: String, val value: String?) {
    ALL("Любой", null),
    TV("Сериал", "tv"),
    MOVIE("Фильм", "movie"),
    OVA("OVA", "ova"),
    ONA("ONA", "ona"),
    SPECIAL("Спешл", "special,tv_special"),
}

enum class CatalogOrder(val title: String, val value: String?, val summary: String) {
    DEFAULT("Как в подборке", null, ""),
    RANKED("Рейтинг MAL", "ranked", "по рейтингу MAL"),
    RANKED_SHIKI("Рейтинг Шикимори", "ranked_shiki", "по рейтингу Шикимори"),
    POPULARITY("Популярность", "popularity", "по популярности"),
    NAME("По алфавиту", "name", "по алфавиту"),
    AIRED("Дата выхода", "aired_on", "по дате выхода"),
    EPISODES("Число серий", "episodes", "по числу серий"),
    RANDOM("Случайно", "random", "в случайном порядке"),
    ID("По ID", "id", "по ID"),
}

@Serializable
data class CatalogStudio(val id: Long, val name: String)

/**
 * What the home feed shows: everything Shikimori can filter by. Saved in the settings as JSON (fields
 * of older versions keep their names). Episode length and count are checked here, on the loaded pages:
 * Shikimori only knows three length groups and no episode count.
 */
@Serializable
data class CatalogFilter(
    val listing: CatalogListing = CatalogListing.ONGOING,
    /** The single kind of older versions; [kinds] is used now. */
    val kind: CatalogKind = CatalogKind.ALL,
    /** Genres, themes a title must have — all of them. */
    val genres: Set<Int> = emptySet(),
    /** A season from the quick list: "fall_2026", "2025", "2023_2024"… (the slider is [yearFrom]…[yearTo]). */
    val season: String? = null,
    val order: CatalogOrder = CatalogOrder.DEFAULT,
    /** anons, ongoing, released, latest — any of them. */
    val statuses: Set<String> = emptySet(),
    /** tv, tv_13, movie… — any of them. */
    val kinds: Set<String> = emptySet(),
    /** Genres and themes a title must not have. */
    val excludedGenres: Set<Int> = emptySet(),
    /** Сёнен, Сёдзё… (a title has one, so it is a single choice). */
    val demographic: Int? = null,
    /** Years of the slider; null — open end. */
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    /** Seasons of the year, when the slider is at one year. */
    val quarters: Set<String> = emptySet(),
    val minScore: Int? = null,
    /** Episode length in minutes; null — open end. */
    val durationFrom: Int? = null,
    val durationTo: Int? = null,
    val episodesFrom: Int? = null,
    val episodesTo: Int? = null,
    /** g, pg, pg_13, r, r_plus — any of them. */
    val ratings: Set<String> = emptySet(),
    /** manga, light_novel, original… — any of them. */
    val origins: Set<String> = emptySet(),
    val studio: CatalogStudio? = null,
    /**
     * «Одиночный фильм»: films with no TV series among the titles Shikimori links to them (OVA, specials and other
     * films may be there) — a film of its own, not one of a series.
     */
    val standaloneMovie: Boolean = false,
    /** «Моя библиотека»: lists of «Избранное» (or [LibraryKeys]) a title must be in — any of them. */
    val libraryIn: Set<Long> = emptySet(),
    /** «Моя библиотека»: lists of «Избранное» (or [LibraryKeys]) a title must not be in. */
    val libraryOut: Set<Long> = emptySet(),
) {
    /** Kinds to ask for («TV-сериал» covers its short, average and long ones). */
    val allKinds: Set<String>
        get() {
            val set = kinds.ifEmpty { kind.value?.split(',')?.toSet().orEmpty() }
            return if ("tv" in set) set - CatalogOptions.TV_LENGTHS.map { it.value }.toSet() else set
        }

    val hasYears: Boolean get() = yearFrom != null || yearTo != null

    /** Kinds Shikimori is asked for: «Одиночный фильм» is a film. */
    val requestKinds: Set<String> get() = if (standaloneMovie) setOf("movie") else allKinds

    val hasLibrary: Boolean get() = libraryIn.isNotEmpty() || libraryOut.isNotEmpty()

    /**
     * The titles of «Моя библиотека» this filter lets through, from what the user did with them ([marks]); [lists] —
     * the lists of «Избранное» there are (a deleted one is not a filter any more). Null — no library filter.
     */
    fun libraryPick(marks: LibraryMarks, lists: Set<Long>): LibraryPick? {
        fun known(key: Long) = key == LibraryKeys.FAVORITES || key == LibraryKeys.STARTED || key in lists
        val inKeys = libraryIn.filter(::known)
        val outKeys = libraryOut.filter(::known)
        if (inKeys.isEmpty() && outKeys.isEmpty()) return null
        return LibraryPick(
            include = if (inKeys.isEmpty()) null else inKeys.flatMapTo(HashSet()) { marks.idsOf(it) },
            exclude = outKeys.flatMapTo(HashSet()) { marks.idsOf(it) },
        )
    }

    /** Shikimori season string: the slider when it is moved, else the quick pick. */
    fun seasonValue(now: Calendar = Calendar.getInstance()): String? {
        if (!hasYears) return season
        val from = yearFrom ?: CatalogYears.API_MIN
        val to = yearTo ?: CatalogYears.max(now)
        if (from == to) {
            val q = CatalogOptions.QUARTERS.map { it.value }.filter { it in quarters }
            return if (q.isEmpty()) "$from" else q.joinToString(",") { "${it}_$from" }
        }
        return "${minOf(from, to)}_${maxOf(from, to)}"
    }

    /** Shikimori length groups that cover [durationFrom]…[durationTo]: S < 10 min, D < 30 min, F > 30 min. */
    val durationGroups: String?
        get() {
            if (durationFrom == null && durationTo == null) return null
            val lo = durationFrom ?: 0
            val hi = durationTo ?: Int.MAX_VALUE
            val groups = buildList {
                if (lo < 10) add("S")
                if (lo < 30 && hi >= 10) add("D")
                if (hi > 30) add("F")
            }
            return groups.takeIf { it.size in 1..2 }?.joinToString(",")
        }

    /** Checks Shikimori cannot do: they are applied to the loaded pages. */
    val hasLocalChecks: Boolean
        get() = durationFrom != null || durationTo != null || episodesFrom != null || episodesTo != null ||
            standaloneMovie || hasLibrary

    /** [library] — the titles of «Моя библиотека» to show and to hide ([libraryPick]). */
    fun matchesLocally(a: CatalogAnime, library: LibraryPick? = null): Boolean {
        if (library != null) {
            if (a.id in library.exclude) return false
            if (library.include != null && a.id !in library.include) return false
        }
        if (standaloneMovie && a.standaloneMovie != true) return false
        if (episodesFrom != null || episodesTo != null) {
            val n = if (a.episodes > 0) a.episodes else a.episodesAired
            if (n <= 0) return false
            if (episodesFrom != null && n < episodesFrom) return false
            if (episodesTo != null && n > episodesTo) return false
        }
        val d = a.duration
        if (d != null) {
            if (durationFrom != null && d < durationFrom) return false
            if (durationTo != null && d > durationTo) return false
        }
        return true
    }

    /** Filters set in the sheet; the listing chip is not counted. */
    val activeCount: Int
        get() = listOf(
            allKinds.isNotEmpty(), season != null || hasYears, order != CatalogOrder.DEFAULT, statuses.isNotEmpty(),
            demographic != null, minScore != null, durationFrom != null || durationTo != null,
            episodesFrom != null || episodesTo != null, ratings.isNotEmpty(), origins.isNotEmpty(), studio != null,
            standaloneMovie,
        ).count { it } + genres.size + excludedGenres.size + libraryIn.size + libraryOut.size

    fun withoutSheetFilters() = CatalogFilter(listing = listing)

    /**
     * The filter as it is saved from the sheet: the old single kind becomes [kinds]; with statuses picked,
     * «Онгоинги» and «Анонсы» (which are statuses themselves) give way to «Популярное».
     */
    fun applied(): CatalogFilter {
        var f = if (kind != CatalogKind.ALL) copy(kind = CatalogKind.ALL, kinds = kinds.ifEmpty { allKinds }) else this
        // «Одиночный фильм» is a kind of its own: the other kinds would only be ignored.
        if (f.standaloneMovie && f.kinds.isNotEmpty()) f = f.copy(kinds = emptySet())
        if (f.statuses.isNotEmpty() && f.listing.hasOwnStatus) f = f.copy(listing = CatalogListing.POPULAR)
        return f
    }

    /** A listing chip: «Онгоинги» and «Анонсы» replace the statuses picked in the sheet. */
    fun withListing(listing: CatalogListing): CatalogFilter =
        copy(listing = listing, statuses = if (listing.hasOwnStatus) emptySet() else statuses)
}

private val CatalogListing.hasOwnStatus: Boolean
    get() = this == CatalogListing.ONGOING || this == CatalogListing.ANNOUNCED

/**
 * The titles «Моя библиотека» lets through, by Shikimori id: [include] — only these (null — any), [exclude] — not these.
 */
data class LibraryPick(val include: Set<Long>?, val exclude: Set<Long>)

data class FilterOption(val value: String, val title: String)

object CatalogOptions {
    val STATUSES = listOf(
        FilterOption("anons", "Анонс"), FilterOption("ongoing", "Сейчас выходит"),
        FilterOption("released", "Вышло"), FilterOption("latest", "Недавно вышло"),
    )
    val KINDS = listOf(
        FilterOption("tv", "TV-сериал"), FilterOption("movie", "Фильм"), FilterOption("ova", "OVA"),
        FilterOption("ona", "ONA"), FilterOption("special", "Спецвыпуск"), FilterOption("tv_special", "TV-спецвыпуск"),
        FilterOption("music", "Клип"), FilterOption("pv", "Проморолик"), FilterOption("cm", "Реклама"),
    )
    val TV_LENGTHS = listOf(
        FilterOption("tv_13", "Короткие"), FilterOption("tv_24", "Средние"), FilterOption("tv_48", "Длинные"),
    )
    val RATINGS = listOf(
        FilterOption("g", "G"), FilterOption("pg", "PG"), FilterOption("pg_13", "PG-13"),
        FilterOption("r", "R-17"), FilterOption("r_plus", "R+"),
    )
    val ORIGINS = listOf(
        FilterOption("manga", "Манга"), FilterOption("web_manga", "Веб-манга"), FilterOption("four_koma_manga", "Ёнкома"),
        FilterOption("light_novel", "Ранобэ"), FilterOption("web_novel", "Веб-новелла"), FilterOption("novel", "Роман"),
        FilterOption("visual_novel", "Визуальная новелла"), FilterOption("game", "Игра"), FilterOption("card_game", "Карточная игра"),
        FilterOption("original", "Оригинал"), FilterOption("book", "Книга"), FilterOption("picture_book", "Книжка с картинками"),
        FilterOption("music", "Музыка"), FilterOption("radio", "Радио"), FilterOption("mixed_media", "Медиамикс"),
        FilterOption("other", "Другое"),
    )
    val QUARTERS = listOf(
        FilterOption("winter", "Зима"), FilterOption("spring", "Весна"), FilterOption("summer", "Лето"), FilterOption("fall", "Осень"),
    )
    val SCORES = listOf(6, 7, 8)

    /** Episode length steps of the slider, minutes: the first and the last are open ends. */
    val DURATION_STEPS = listOf(0, 5, 10, 15, 20, 25, 30, 45, 60, 90, 120)

    /** Episode count steps of the slider: the first and the last are open ends. */
    val EPISODE_STEPS = listOf(1, 2, 4, 6, 8, 10, 12, 13, 16, 20, 24, 26, 30, 40, 50, 64, 75, 100, 150, 200)

    fun title(options: List<FilterOption>, value: String): String = options.firstOrNull { it.value == value }?.title ?: value
}

object CatalogYears {
    /** The left end of the slider means «and before». */
    const val MIN = 1960
    const val API_MIN = 1917

    fun max(now: Calendar = Calendar.getInstance()): Int = now.get(Calendar.YEAR) + 1
}

data class CatalogGenre(val id: Int, val title: String)

/** Shikimori genres (new ids: genres, themes and audiences are separate lists there). */
object CatalogGenres {
    val genres = listOf(
        CatalogGenre(1, "Экшен"), CatalogGenre(2, "Приключения"), CatalogGenre(4, "Комедия"), CatalogGenre(8, "Драма"),
        CatalogGenre(10, "Фэнтези"), CatalogGenre(22, "Романтика"), CatalogGenre(36, "Повседневность"),
        CatalogGenre(24, "Фантастика"), CatalogGenre(37, "Сверхъестественное"), CatalogGenre(7, "Тайна"),
        CatalogGenre(117, "Триллер"), CatalogGenre(14, "Ужасы"), CatalogGenre(30, "Спорт"), CatalogGenre(543, "Гурман"),
        CatalogGenre(5, "Авангард"), CatalogGenre(9, "Этти"), CatalogGenre(133, "Сёнен-ай"), CatalogGenre(129, "Сёдзё-ай"),
    )

    /** Shown only with 18+ switched on in the settings. */
    val adult = listOf(CatalogGenre(539, "Эротика"), CatalogGenre(12, "Хентай"), CatalogGenre(33, "Яой"), CatalogGenre(34, "Юри"))

    val demographics = listOf(
        CatalogGenre(27, "Сёнен"), CatalogGenre(25, "Сёдзё"), CatalogGenre(42, "Сэйнэн"), CatalogGenre(43, "Дзёсей"),
        CatalogGenre(15, "Детское"),
    )

    val themes = listOf(
        CatalogGenre(130, "Исэкай"), CatalogGenre(23, "Школа"), CatalogGenre(17, "Боевые искусства"), CatalogGenre(18, "Меха"),
        CatalogGenre(31, "Супер сила"), CatalogGenre(40, "Психологическое"), CatalogGenre(13, "Исторический"),
        CatalogGenre(38, "Военное"), CatalogGenre(39, "Детектив"), CatalogGenre(35, "Гарем"), CatalogGenre(106, "Реинкарнация"),
        CatalogGenre(103, "Видеоигры"), CatalogGenre(19, "Музыка"), CatalogGenre(20, "Пародия"), CatalogGenre(6, "Мифология"),
        CatalogGenre(32, "Вампиры"), CatalogGenre(29, "Космос"), CatalogGenre(21, "Самураи"), CatalogGenre(141, "Выживание"),
        CatalogGenre(111, "Путешествие во времени"), CatalogGenre(113, "Городское фэнтези"), CatalogGenre(104, "Взрослые персонажи"),
        CatalogGenre(105, "Жестокость"), CatalogGenre(146, "Игра с высокими ставками"), CatalogGenre(118, "Спортивные единоборства"),
        CatalogGenre(102, "Командный спорт"), CatalogGenre(3, "Гонки"), CatalogGenre(119, "CGDCT"), CatalogGenre(140, "Иясикэй"),
        CatalogGenre(112, "Гэг-юмор"), CatalogGenre(107, "Любовный многоугольник"), CatalogGenre(151, "Романтический подтекст"),
        CatalogGenre(125, "Реверс-гарем"), CatalogGenre(110, "Злодейка"), CatalogGenre(124, "Махо-сёдзё"),
        CatalogGenre(139, "Работа"), CatalogGenre(147, "Медицина"), CatalogGenre(134, "Забота о детях"), CatalogGenre(148, "Питомцы"),
        CatalogGenre(149, "Образовательное"), CatalogGenre(138, "Организованная преступность"), CatalogGenre(131, "Хулиганы"),
        CatalogGenre(137, "Культура отаку"), CatalogGenre(136, "Шоу-бизнес"), CatalogGenre(142, "Исполнительское искусство"),
        CatalogGenre(108, "Изобразительное искусство"), CatalogGenre(145, "Идолы (жен.)"), CatalogGenre(150, "Идолы (муж.)"),
        CatalogGenre(11, "Стратегические игры"), CatalogGenre(143, "Антропоморфизм"), CatalogGenre(144, "Кроссдрессинг"),
        CatalogGenre(135, "Магическая смена пола"), CatalogGenre(114, "Удостоено наград"),
    )

    /** Ids of older versions that are named differently now. */
    private val legacy = listOf(CatalogGenre(16, "Магия"), CatalogGenre(541, "Работа"))

    private val byId = (genres + adult + demographics + themes + legacy).associateBy { it.id }

    fun title(id: Int): String? = byId[id]?.title
}

/** Studios with the most popular titles, the most popular first. */
object CatalogStudios {
    val all = listOf(
        CatalogStudio(7, "J.C.Staff"), CatalogStudio(56, "A-1 Pictures"), CatalogStudio(11, "Madhouse"),
        CatalogStudio(4, "Bones"), CatalogStudio(10, "Production I.G"), CatalogStudio(569, "MAPPA"),
        CatalogStudio(300, "SILVER LINK."), CatalogStudio(1835, "CloverWorks"),
        CatalogStudio(73, "TMS Entertainment"), CatalogStudio(1, "Studio Pierrot"),
        CatalogStudio(2, "Kyoto Animation"), CatalogStudio(858, "Wit Studio"), CatalogStudio(95, "Doga Kobo"),
        CatalogStudio(37, "Studio Deen"), CatalogStudio(839, "LIDENFILMS"), CatalogStudio(441, "8bit"),
        CatalogStudio(456, "Lerche"), CatalogStudio(314, "White Fox"), CatalogStudio(43, "ufotable"),
        CatalogStudio(287, "David Production"), CatalogStudio(112, "Brain's Base"), CatalogStudio(44, "Shaft"),
        CatalogStudio(132, "P.A. Works"), CatalogStudio(18, "Toei Animation"), CatalogStudio(14, "Sunrise"),
        CatalogStudio(28, "OLM"), CatalogStudio(91, "feel."), CatalogStudio(51, "Diomedéa"),
        CatalogStudio(290, "Kinema Citrus"), CatalogStudio(439, "Project No.9"), CatalogStudio(803, "Trigger"),
        CatalogStudio(247, "Shin-Ei Animation"), CatalogStudio(1379, "Zero-G"), CatalogStudio(911, "Passione"),
        CatalogStudio(1258, "Bandai Namco Pictures"), CatalogStudio(3, "Gonzo"), CatalogStudio(21, "Studio Ghibli"),
        CatalogStudio(41, "Satelight"), CatalogStudio(605, "C2C"), CatalogStudio(1974, "ENGI"),
        CatalogStudio(200, "Tezuka Productions"), CatalogStudio(27, "Xebec"), CatalogStudio(30, "Ajia-do"),
        CatalogStudio(1591, "Science SARU"), CatalogStudio(1857, "Geek Toys"), CatalogStudio(1264, "EMT Squared"),
        CatalogStudio(1978, "Maho Film"), CatalogStudio(163, "asread."), CatalogStudio(35, "Seven Arcs"),
        CatalogStudio(957, "Connect"), CatalogStudio(118, "SynergySP"), CatalogStudio(1993, "Studio Bind"),
        CatalogStudio(309, "GoHands"), CatalogStudio(1109, "Orange"), CatalogStudio(418, "Studio Gokumi"),
        CatalogStudio(1722, "Bibury Animation Studios"), CatalogStudio(6, "Gainax"), CatalogStudio(218, "Zexcs"),
        CatalogStudio(3045, "Bones Film"), CatalogStudio(2037, "Okuruto Noboru"),
        CatalogStudio(1874, "Arvo Animation"), CatalogStudio(1997, "Studio KAI"),
        CatalogStudio(1687, "Yokohama Animation Lab"), CatalogStudio(291, "CoMix Wave Films"),
        CatalogStudio(94, "Telecom Animation Film"), CatalogStudio(1567, "Nut"), CatalogStudio(852, "Nexus"),
        CatalogStudio(894, "Graphinica"), CatalogStudio(1103, "TROYCA"), CatalogStudio(1087, "Lay-duce"),
        CatalogStudio(1967, "Drive"), CatalogStudio(1278, "Signal.MD"), CatalogStudio(1471, "Platinum Vision"),
        CatalogStudio(1440, "Felix Film"), CatalogStudio(32, "Manglobe"), CatalogStudio(120, "TNK"),
        CatalogStudio(397, "Bridge"), CatalogStudio(1295, "PINE JAM"), CatalogStudio(346, "Hoods Entertainment"),
        CatalogStudio(70, "Nomad"), CatalogStudio(1033, "Studio Colorido"), CatalogStudio(2246, "studio MOTHER"),
        CatalogStudio(1547, "Blade"), CatalogStudio(1828, "Lapin Track"), CatalogStudio(103, "Tatsunoko Production"),
        CatalogStudio(8, "Artland"), CatalogStudio(1053, "Production IMS"), CatalogStudio(1127, "Studio 3Hz"),
        CatalogStudio(951, "NAZ"), CatalogStudio(1075, "C-Station"), CatalogStudio(1237, "Millepensee"),
        CatalogStudio(2097, "HORNETS"), CatalogStudio(1244, "Studio VOLN"), CatalogStudio(1393, "Geno Studio"),
        CatalogStudio(48, "AIC"), CatalogStudio(1119, "Shuka"), CatalogStudio(47, "Khara"),
        CatalogStudio(1444, "Egg Firm"), CatalogStudio(179, "A.C.G.T."), CatalogStudio(478, "Studio Blanc."),
        CatalogStudio(2201, "Studio Palette"), CatalogStudio(1774, "LAN Studio"),
        CatalogStudio(1893, "CygamesPictures"), CatalogStudio(406, "Asahi Production"), CatalogStudio(1299, "AXsiZ"),
        CatalogStudio(1209, "Studio A-CAT"), CatalogStudio(2554, "Gekkou"), CatalogStudio(436, "AIC Build"),
        CatalogStudio(36, "Gallop"), CatalogStudio(13, "Studio 4°C"), CatalogStudio(2705, "TOHO animation STUDIO"),
        CatalogStudio(555, "Studio Chizu"), CatalogStudio(2674, "BUG FILMS"), CatalogStudio(1873, "Silver"),
        CatalogStudio(1692, "Revoroot"), CatalogStudio(1350, "B.CMAY PICTURES"), CatalogStudio(2600, "Cloud Hearts"),
        CatalogStudio(2205, "Studio Kafka"), CatalogStudio(96, "Yumeta Company"),    )

    fun search(query: String): List<CatalogStudio> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return all
        return all.filter { it.name.lowercase().contains(q) }
    }
}

data class SeasonOption(val value: String, val title: String)

private val QUARTER_NAMES = listOf("winter" to "Зима", "spring" to "Весна", "summer" to "Лето", "fall" to "Осень")

/**
 * Quick season choices, relative to [now] (as on Shikimori): the next season, this one and the two before it,
 * this year, the last one and the two years before.
 */
fun seasonOptions(now: Calendar = Calendar.getInstance()): List<SeasonOption> {
    val year = now.get(Calendar.YEAR)
    val quarter = now.get(Calendar.MONTH) / 3
    fun season(offset: Int): SeasonOption {
        val index = quarter + offset
        val y = year + Math.floorDiv(index, 4)
        val (key, name) = QUARTER_NAMES[Math.floorMod(index, 4)]
        return SeasonOption("${key}_$y", "$name $y")
    }
    return listOf(season(1), season(0), season(-1), season(-2)) + listOf(
        SeasonOption("$year", "$year год"),
        SeasonOption("${year - 1}", "${year - 1} год"),
        SeasonOption("${year - 3}_${year - 2}", "${year - 3}–${year - 2}"),
    )
}

/** «Осень 2026», «2025 год», «2010–2015», «2010-е» — any Shikimori season string, also a list of them. */
fun seasonTitle(value: String): String {
    val names = QUARTER_NAMES.toMap()
    return value.split(',').joinToString(", ") { part ->
        val p = part.trim()
        val pieces = p.split('_')
        when {
            pieces.size == 2 && pieces[0] in names -> "${names[pieces[0]]} ${pieces[1]}"
            pieces.size == 2 && pieces.all { it.toIntOrNull() != null } ->
                if (pieces[0].toInt() <= CatalogYears.API_MIN) "до ${pieces[1]}" else "${pieces[0]}–${pieces[1]}"
            p.matches(Regex("\\d{3}x")) -> "${p.dropLast(1)}0-е"
            p.matches(Regex("\\d{4}")) -> "$p год"
            else -> p.replace('_', '–')
        }
    }
}
