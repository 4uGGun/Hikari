package app.hikari.data

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Fonts of the interface. */
enum class ThemeFont(val title: String) {
    MANROPE("Manrope"),
    SYSTEM("Системный"),
    SERIF("С засечками"),
    MONO("Моноширинный"),
}

/** Decorations drawn over the screens: falling petals, snow, leaves or fireflies. */
enum class SeasonEffect(val title: String) {
    OFF("Нет"),
    AUTO("По сезону"),
    SAKURA("Сакура"),
    SNOW("Снег"),
    LEAVES("Листопад"),
    FIREFLIES("Светлячки"),
    ;

    /** What is drawn in [month] (1–12): [AUTO] gives snow in winter, sakura in spring, fireflies in summer, leaves in autumn. */
    fun resolve(month: Int): SeasonEffect? = when (this) {
        OFF -> null
        AUTO -> when (month) {
            12, 1, 2 -> SNOW
            3, 4, 5 -> SAKURA
            6, 7, 8 -> FIREFLIES
            else -> LEAVES
        }
        else -> this
    }
}

/** Speed of the screen transitions. */
enum class Motion(val title: String) {
    NORMAL("Обычные"),
    FAST("Быстрые"),
    OFF("Без анимации"),
}

/** Size of the posters in the grids. */
enum class CardSize(val title: String, val scale: Float) {
    SMALL("Мелкие", 0.74f),
    MEDIUM("Обычные", 1f),
    LARGE("Крупные", 1.3f),
}

/** Rows of «Главная» above the feed: the user picks which are shown and in what order. */
enum class HomeSection(val title: String, val description: String) {
    CONTINUE("Продолжить просмотр", "Недосмотренные серии — сразу в плеер"),
    LISTING("Подборки и фильтры", "Популярное, онгоинги, анонсы и фильтры каталога"),
    ;

    companion object {
        val DEFAULT = listOf(CONTINUE, LISTING)

        /** null — never set: [DEFAULT]. An empty text — every row is hidden. */
        fun decode(raw: String?): List<HomeSection> {
            if (raw == null) return DEFAULT
            return raw.split(',').mapNotNull { v -> entries.firstOrNull { it.name == v.trim() } }.distinct()
        }

        fun encode(list: List<HomeSection>): String = list.distinct().joinToString(",") { it.name }
    }
}

/** Colours the user picked by hand for one mode; null — made from the theme as usual. */
@Serializable
data class ThemeColors(
    val background: Long? = null,
    /** Cards, panels and fields. */
    val surface: Long? = null,
    val text: Long? = null,
    /** The main buttons («Смотреть», «Готово»). */
    val cta: Long? = null,
) {
    val isEmpty: Boolean get() = background == null && surface == null && text == null && cta == null
}

/** A calm accent: [dark] is for the dark mode, [light] for the light one. */
data class AccentPair(val name: String, val dark: Long, val light: Long)

/** The seven accents Hikari had before themes. */
val ClassicAccents: List<AccentPair> = listOf(
    AccentPair("Небо", 0xFF8AB4F8, 0xFF2F64C8),
    AccentPair("Графит", 0xFFC9C9CE, 0xFF4A4A52),
    AccentPair("Шалфей", 0xFF9DC7A4, 0xFF3C7448),
    AccentPair("Лаванда", 0xFFB7AAF0, 0xFF5E4BB4),
    AccentPair("Персик", 0xFFF0B48F, 0xFFAA5B26),
    AccentPair("Песок", 0xFFD8C39C, 0xFF846634),
    AccentPair("Роза", 0xFFE9A7B6, 0xFFA9445E),
)

/**
 * The whole look of the interface: colours, shapes, type, glass, motion and effects. The default value is
 * exactly the look Hikari always had. Kept as JSON in the settings and shared as a short code.
 */
@Serializable
data class AppTheme(
    val name: String = DEFAULT_NAME,
    /** Accent of the dark mode (ARGB). */
    val accent: Long = 0xFF8AB4F8,
    /** Accent of the light mode (ARGB). */
    val accentLight: Long = 0xFF2F64C8,
    /** 0 — calm monochrome buttons and switches, 1 — they take the accent. */
    val colorful: Float = 0f,
    /** How much the backgrounds lean to the accent: 0 — neutral grey, 1 — clearly tinted. */
    val tint: Float = 0f,
    /** Android 12+: the accent comes from the wallpaper. */
    val wallpaper: Boolean = false,
    val dark: ThemeColors = ThemeColors(),
    val light: ThemeColors = ThemeColors(),
    /** Roundness of cards and buttons: 0 — square, 1 — as designed, 2 — very round. */
    val corners: Float = 1f,
    val font: ThemeFont = ThemeFont.MANROPE,
    /** Added to every font weight: −200…+200. */
    val weight: Int = 0,
    val textScale: Float = 1f,
    /** Everything bigger or smaller: paddings, icons, cards and text. */
    val uiScale: Float = 1f,
    /** Opacity of the glass bars: 0.5 — see-through, 1 — solid. */
    val glass: Float = DEFAULT_GLASS,
    val glassBorder: Boolean = true,
    val effect: SeasonEffect = SeasonEffect.OFF,
    val motion: Motion = Motion.NORMAL,
) {
    /** Every value in its range: a code from another version or edited by hand can hold anything. */
    fun normalized(): AppTheme = copy(
        name = name.trim().take(MAX_NAME).ifBlank { DEFAULT_NAME },
        accent = accent.opaque(),
        accentLight = accentLight.opaque(),
        colorful = colorful.finite(0f).coerceIn(0f, 1f),
        tint = tint.finite(0f).coerceIn(0f, 1f),
        dark = dark.opaque(),
        light = light.opaque(),
        corners = corners.finite(1f).coerceIn(0f, MAX_CORNERS),
        weight = weight.coerceIn(-MAX_WEIGHT, MAX_WEIGHT),
        textScale = textScale.finite(1f).coerceIn(MIN_TEXT, MAX_TEXT),
        uiScale = uiScale.finite(1f).coerceIn(MIN_UI, MAX_UI),
        glass = glass.finite(DEFAULT_GLASS).coerceIn(MIN_GLASS, 1f),
    )

    /** The same look, whatever the names. */
    fun looksLike(other: AppTheme): Boolean = copy(name = other.name) == other

    fun toJson(): String = ThemeCodes.json.encodeToString(serializer(), normalized())

    companion object {
        const val DEFAULT_NAME = "Hikari"
        const val DEFAULT_GLASS = 0.92f
        const val MIN_GLASS = 0.5f
        const val MAX_CORNERS = 2f
        const val MAX_WEIGHT = 200
        const val MIN_TEXT = 0.85f
        const val MAX_TEXT = 1.3f
        const val MIN_UI = 0.85f
        const val MAX_UI = 1.15f
        const val MAX_NAME = 40

        /** The look of the versions before themes: one of the [ClassicAccents]. */
        fun classic(accent: Int): AppTheme {
            val a = ClassicAccents.getOrElse(accent) { ClassicAccents[0] }
            return AppTheme(accent = a.dark, accentLight = a.light)
        }

        fun fromJson(raw: String): AppTheme? =
            runCatching { ThemeCodes.json.decodeFromString(serializer(), raw).normalized() }.getOrNull()
    }
}

private fun Float.finite(fallback: Float) = if (isNaN() || isInfinite()) fallback else this

private fun Long.opaque(): Long = (this and 0xFFFFFFL) or 0xFF000000L

private fun ThemeColors.opaque() = ThemeColors(background?.opaque(), surface?.opaque(), text?.opaque(), cta?.opaque())

/** Ready themes of the editor; the first is the look Hikari had from the start. */
val ThemePresets: List<AppTheme> = listOf(
    AppTheme(),
    AppTheme(
        name = "Сакура",
        accent = 0xFFF5A9C4,
        accentLight = 0xFFB83A6A,
        colorful = 0.55f,
        tint = 0.55f,
        corners = 1.35f,
        effect = SeasonEffect.SAKURA,
    ),
    AppTheme(
        name = "Неон",
        accent = 0xFF6FF3FF,
        accentLight = 0xFF00818F,
        colorful = 1f,
        tint = 0.7f,
        weight = 100,
        dark = ThemeColors(background = 0xFF07060F),
        glass = 0.78f,
    ),
    AppTheme(
        name = "Манга",
        accent = 0xFFFF5A4E,
        accentLight = 0xFFC8231A,
        colorful = 0.35f,
        corners = 0.25f,
        font = ThemeFont.SERIF,
        weight = 100,
        dark = ThemeColors(background = 0xFF111111, text = 0xFFF2EEE6),
        light = ThemeColors(background = 0xFFF3EFE6, surface = 0xFFFFFCF5, text = 0xFF141414),
    ),
    AppTheme(
        name = "Полночь",
        accent = 0xFFA5B8FF,
        accentLight = 0xFF3F51B5,
        colorful = 0.3f,
        tint = 1f,
        dark = ThemeColors(background = 0xFF080C18),
    ),
    AppTheme(
        name = "Закат",
        accent = 0xFFFFB07C,
        accentLight = 0xFFBF4F14,
        colorful = 0.7f,
        tint = 0.65f,
        corners = 1.2f,
    ),
    AppTheme(
        name = "Матча",
        accent = 0xFFA9D8A0,
        accentLight = 0xFF3E7C45,
        colorful = 0.5f,
        tint = 0.6f,
        corners = 1.5f,
        light = ThemeColors(background = 0xFFF1F4EC),
    ),
    AppTheme(
        name = "Терминал",
        accent = 0xFF7CFF9B,
        accentLight = 0xFF0E7A34,
        colorful = 0.8f,
        corners = 0.4f,
        font = ThemeFont.MONO,
        dark = ThemeColors(background = 0xFF050806),
    ),
)

/** Themes as short codes and hikari://theme links to share. */
object ThemeCodes {
    const val LINK_PREFIX = "hikari://theme?d="
    private const val MAX_BYTES = 16 * 1024

    internal val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = false
    }

    private val LINK = Regex("""hikari://theme\?(?:[^\s#]*&)?d=([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val CODE = Regex("""[A-Za-z0-9_-]{16,}""")
    private val BARE = Regex("""[A-Za-z0-9_-]+""")

    /** The theme packed: JSON without the default values, deflated, in URL-safe Base64. */
    fun encode(theme: AppTheme): String {
        val bytes = theme.toJson().toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                if (n == 0 && deflater.needsInput()) break
                out.write(buffer, 0, n)
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
        } finally {
            deflater.end()
        }
    }

    fun link(theme: AppTheme): String = LINK_PREFIX + encode(theme)

    /**
     * The code of a hikari://theme link in [text], the whole text when it is a single code (the default theme
     * packs into just 14 letters), or the longest code-like word there.
     */
    internal fun extract(text: String): String? {
        LINK.find(text)?.let { return it.groupValues[1] }
        text.trim().takeIf { BARE.matches(it) }?.let { return it }
        return CODE.findAll(text).map { it.value }.maxByOrNull { it.length }
    }

    /** The theme of a code or a link anywhere in [text]; null — there is none or it is broken. */
    fun decode(text: String): AppTheme? {
        val code = extract(text) ?: return null
        val raw = runCatching { Base64.getUrlDecoder().decode(code) }.getOrNull() ?: return null
        val inflater = Inflater()
        val bytes = try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (!inflater.finished()) {
                val n = runCatching { inflater.inflate(buffer) }.getOrElse { return null }
                if (n == 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) return null
            }
            if (!inflater.finished()) return null
            out.toByteArray()
        } finally {
            inflater.end()
        }
        return AppTheme.fromJson(String(bytes, Charsets.UTF_8))
    }
}

/** The bars, «Главная», the poster grid and the player buttons kept with a look. A null value is left as it is. */
@Serializable
data class LookLayout(
    val tabs: String? = null,
    val startTab: String? = null,
    val navStyle: String? = null,
    val navLabels: String? = null,
    val home: String? = null,
    val cardSize: String? = null,
    val posterScore: Boolean? = null,
    val posterSubtitle: Boolean? = null,
    val player: String? = null,
    val showBack: Boolean? = null,
    val showTitle: Boolean? = null,
    val showSeekBar: Boolean? = null,
    val grid: GridLook? = null,
)

/** A look of «Мои темы»: a theme and, with [layout], the bars, «Главная» and the player as they were. */
@Serializable
data class SavedLook(
    val name: String,
    val theme: AppTheme,
    val layout: LookLayout? = null,
    val savedAt: Long = 0,
)

object SavedLooks {
    const val MAX = 12

    fun decode(raw: String?): List<SavedLook> {
        if (raw.isNullOrBlank()) return emptyList()
        val list = runCatching { ThemeCodes.json.decodeFromString(ListSerializer(SavedLook.serializer()), raw) }.getOrNull()
        return list.orEmpty().take(MAX).map { it.copy(name = it.name.trim().take(AppTheme.MAX_NAME), theme = it.theme.normalized()) }
    }

    fun encode(list: List<SavedLook>): String =
        ThemeCodes.json.encodeToString(ListSerializer(SavedLook.serializer()), list.take(MAX))
}

/** [ThemeMode.SCHEDULE]: is [hour] in the dark part of the day — from [from] (inclusive) to [to], across midnight too. */
fun isNightHour(hour: Int, from: Int, to: Int): Boolean = when {
    from == to -> false
    from < to -> hour in from until to
    else -> hour >= from || hour < to
}
