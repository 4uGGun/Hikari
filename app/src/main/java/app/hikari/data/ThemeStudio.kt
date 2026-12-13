package app.hikari.data

import kotlin.math.abs
import kotlin.random.Random

/**
 * Undo and redo of the theme studio. Every change is a step; quick changes of one control (a finger dragging
 * over the colour square, the pad of «Сила цвета») with the same [key] within [MERGE_MS] become one step, so
 * «Отменить» goes back to where the finger started.
 */
data class EditHistory<T>(
    val present: T,
    val past: List<T> = emptyList(),
    val future: List<T> = emptyList(),
    private val lastKey: String? = null,
    private val lastAt: Long = 0L,
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    /** [value] as the new present. A [key] merges it with the last step made by the same control. */
    fun push(value: T, key: String? = null, now: Long = System.currentTimeMillis()): EditHistory<T> {
        if (value == present) return copy(lastKey = key, lastAt = now)
        val merge = key != null && key == lastKey && now - lastAt in 0..MERGE_MS && past.isNotEmpty()
        return if (merge) {
            copy(present = value, future = emptyList(), lastAt = now)
        } else {
            EditHistory(value, (past + present).takeLast(MAX), emptyList(), key, now)
        }
    }

    fun undo(): EditHistory<T> {
        if (past.isEmpty()) return this
        return EditHistory(past.last(), past.dropLast(1), listOf(present) + future)
    }

    fun redo(): EditHistory<T> {
        if (future.isEmpty()) return this
        return EditHistory(future.first(), (past + present).takeLast(MAX), future.drop(1))
    }

    companion object {
        const val MAX = 60
        const val MERGE_MS = 1_200L
    }
}

typealias ThemeHistory = EditHistory<AppTheme>

/**
 * Everything the studio changes: the theme and the layout — the poster grid, the rows of «Главная» and the
 * bottom bar. One value, so one «Отменить» undoes any of it.
 */
data class StudioLook(
    val theme: AppTheme,
    val grid: GridLook = GridLook(),
    val posterScore: Boolean = true,
    val posterSubtitle: Boolean = true,
    val home: List<HomeSection> = HomeSection.DEFAULT,
    val navStyle: NavBarStyle = NavBarStyle.FLOATING,
    val navLabels: NavLabels = NavLabels.ALWAYS,
    val details: DetailsLook = DetailsLook(),
    val filters: FilterPlacement = FilterPlacement.ROW,
) {
    /** [settings] drawn with this look. */
    fun applyTo(settings: AppSettings): AppSettings = settings.copy(
        theme = theme,
        grid = grid,
        posterScore = posterScore,
        posterSubtitle = posterSubtitle,
        homeSections = home,
        navStyle = navStyle,
        navLabels = navLabels,
        details = details,
        filterPlacement = filters,
    )

    /** The layout a saved look carries, put over this one; what it does not carry stays. */
    fun withLayout(layout: LookLayout?): StudioLook {
        if (layout == null) return this
        return copy(
            grid = layout.grid?.normalized() ?: grid,
            posterScore = layout.posterScore ?: posterScore,
            posterSubtitle = layout.posterSubtitle ?: posterSubtitle,
            home = layout.home?.let { HomeSection.decode(it) } ?: home,
            navStyle = layout.navStyle?.let { v -> NavBarStyle.entries.firstOrNull { it.name == v } } ?: navStyle,
            navLabels = layout.navLabels?.let { v -> NavLabels.entries.firstOrNull { it.name == v } } ?: navLabels,
        )
    }

    companion object {
        /** Everything the studio changes as on the first start: «Сбросить всё». */
        val DEFAULT: StudioLook get() = of(AppSettings())

        fun of(settings: AppSettings) = StudioLook(
            theme = settings.theme,
            grid = settings.grid,
            posterScore = settings.posterScore,
            posterSubtitle = settings.posterSubtitle,
            home = settings.homeSections,
            navStyle = settings.navStyle,
            navLabels = settings.navLabels,
            details = settings.details,
            filters = settings.filterPlacement,
        )
    }
}

/** How tight the poster grid is: the gaps and the edges in one word. */
enum class GridDensity(val title: String, val gapX: Int, val gapY: Int, val edge: Int) {
    TIGHT("Плотно", 6, 10, 10),
    NORMAL("Обычно", 12, 16, 16),
    AIRY("Просторно", 18, 24, 22),
    ;

    fun applyTo(grid: GridLook): GridLook = grid.copy(gapX = gapX, gapY = gapY, edge = edge)

    companion object {
        /** The density closest to [grid]: what the studio marks as chosen. */
        fun of(grid: GridLook): GridDensity =
            entries.minBy { abs(it.gapX - grid.gapX) + abs(it.gapY - grid.gapY) + abs(it.edge - grid.edge) }
    }
}

/** How strongly the accent colours the interface: the two knobs of «Сила цвета» in one word. */
enum class ThemeIntensity(val title: String, val description: String, val colorful: Float, val tint: Float) {
    CALM("Спокойная", "Нейтральный фон, цвет только в мелочах", 0.15f, 0.1f),
    BALANCED("Сбалансированная", "Цветные кнопки и лёгкий оттенок фона", 0.55f, 0.5f),
    JUICY("Сочная", "Яркие кнопки и цветной фон", 0.95f, 0.9f),
    ;

    companion object {
        /** The intensity closest to the theme: what the studio marks as chosen. */
        fun of(theme: AppTheme): ThemeIntensity =
            entries.minBy { abs(it.colorful - theme.colorful) + abs(it.tint - theme.tint) }
    }
}

/** A value of a control in words: what the user sees instead of «40%». */
data class Step<T>(val value: T, val title: String)

/** The words of the studio for every knob of a theme. */
object ThemeWords {
    val corners = listOf(
        Step(0f, "Острые"),
        Step(0.5f, "Строгие"),
        Step(1f, "Мягкие"),
        Step(1.5f, "Круглые"),
        Step(2f, "Очень круглые"),
    )
    val glass = listOf(
        Step(0.6f, "Прозрачное"),
        Step(0.78f, "Лёгкое"),
        Step(AppTheme.DEFAULT_GLASS, "Матовое"),
        Step(1f, "Сплошное"),
    )
    val weight = listOf(
        Step(-200, "Тонкий"),
        Step(-100, "Лёгкий"),
        Step(0, "Обычный"),
        Step(100, "Плотный"),
        Step(200, "Жирный"),
    )
    val textScale = listOf(
        Step(0.85f, "Мелкий"),
        Step(1f, "Обычный"),
        Step(1.15f, "Крупный"),
        Step(1.3f, "Очень крупный"),
    )
    val uiScale = listOf(
        Step(0.85f, "Плотно"),
        Step(1f, "Обычно"),
        Step(1.15f, "Просторно"),
    )

    /** «Спокойно» … «Сочно»: how much the buttons take the accent. */
    fun colorful(v: Float): String = when {
        v < 0.15f -> "Спокойные кнопки"
        v < 0.45f -> "Мягкий цвет"
        v < 0.8f -> "Яркие кнопки"
        else -> "Сочные кнопки"
    }

    /** How much the backgrounds lean to the accent. */
    fun tint(v: Float): String = when {
        v < 0.15f -> "нейтральный фон"
        v < 0.45f -> "лёгкий оттенок фона"
        v < 0.8f -> "цветной фон"
        else -> "насыщенный фон"
    }

    /** The index of the step nearest to [value]: the chip the studio marks. */
    fun nearest(steps: List<Step<Float>>, value: Float): Int =
        steps.indices.minBy { abs(steps[it].value - value) }

    fun nearestInt(steps: List<Step<Int>>, value: Int): Int =
        steps.indices.minBy { abs(steps[it].value - value) }
}

/**
 * Themes made by the studio itself: a random good-looking one («Случайная») and one from the colours of a
 * picture («Из постера», «Из обоев»). Pure maths on ARGB ints — tested on the JVM.
 */
object ThemeGenerator {
    private val NAMES = listOf(
        "Лунный свет", "Морской бриз", "Вишнёвый сад", "Ночной Токио", "Летний дождь", "Мятный чай",
        "Золотой час", "Туманное утро", "Лавандовое поле", "Северное сияние", "Осенний клён", "Коралловый риф",
        "Звёздная пыль", "Горный ручей", "Персиковый закат", "Тихая гавань", "Неоновый дождь", "Белая ночь",
    )

    /** The dark and the light shade of one colour: readable on the dark and on the light background. */
    fun accentPair(color: Int): Pair<Long, Long> {
        val hsl = ColorMath.toHsl(color)
        val s = hsl[1]
        val dark = ColorMath.ensureContrast(
            ColorMath.fromHsl(hsl[0], s.coerceIn(0f, 0.85f), hsl[2].coerceIn(0.62f, 0.82f)),
            DARK_BG,
            6.0,
        )
        val light = ColorMath.ensureContrast(
            ColorMath.fromHsl(hsl[0], (s + 0.08f).coerceIn(0f, 0.85f), hsl[2].coerceIn(0.3f, 0.45f)),
            LIGHT_BG,
            4.5,
        )
        return dark.argbLong() to light.argbLong()
    }

    /** A theme in the colours of a picture: [colors] — the most telling first (vibrant, then dark ones). */
    fun fromColors(colors: List<Int>, name: String, base: AppTheme = AppTheme()): AppTheme? {
        val main = colors.firstOrNull { ColorMath.toHsl(it)[1] > 0.18f } ?: colors.firstOrNull() ?: return null
        val (dark, light) = accentPair(main)
        val hsl = ColorMath.toHsl(main)
        val grey = hsl[1] < 0.18f
        // The background takes the hue of the darkest colour of the picture, so a blue night poster gives a blue night.
        val deep = colors.minByOrNull { ColorMath.luminance(it) } ?: main
        val deepHsl = ColorMath.toHsl(deep)
        val bgHue = if (deepHsl[1] > 0.12f) deepHsl[0] else hsl[0]
        val bgSat = if (grey) 0.05f else 0.32f
        return base.copy(
            name = name.trim().take(AppTheme.MAX_NAME),
            accent = dark,
            accentLight = light,
            wallpaper = false,
            colorful = if (grey) 0.3f else 0.65f,
            tint = if (grey) 0.2f else 0.55f,
            dark = ThemeColors(background = ColorMath.fromHsl(bgHue, bgSat, 0.055f).argbLong()),
            light = ThemeColors(background = ColorMath.fromHsl(bgHue, bgSat * 0.8f, 0.955f).argbLong()),
        ).normalized()
    }

    /** A random theme that still looks good: a calm hue, one of the tried intensities, shapes and fonts. */
    fun random(random: Random = Random.Default, base: AppTheme = AppTheme()): AppTheme {
        val hue = random.nextFloat() * 360f
        val sat = 0.45f + random.nextFloat() * 0.35f
        val (dark, light) = accentPair(ColorMath.fromHsl(hue, sat, 0.6f))
        val intensity = ThemeIntensity.entries[random.nextInt(ThemeIntensity.entries.size)]
        val font = when (random.nextInt(10)) {
            in 0..5 -> ThemeFont.MANROPE
            6, 7 -> ThemeFont.SYSTEM
            8 -> ThemeFont.SERIF
            else -> ThemeFont.MONO
        }
        val ownBackground = random.nextInt(3) == 0
        return base.copy(
            name = NAMES[random.nextInt(NAMES.size)],
            accent = dark,
            accentLight = light,
            wallpaper = false,
            colorful = intensity.colorful,
            tint = intensity.tint,
            corners = listOf(0.5f, 1f, 1.35f, 1.7f)[random.nextInt(4)],
            font = font,
            weight = if (random.nextInt(4) == 0) 100 else 0,
            glass = listOf(0.78f, 0.86f, AppTheme.DEFAULT_GLASS)[random.nextInt(3)],
            dark = if (ownBackground) ThemeColors(background = ColorMath.fromHsl(hue, 0.35f, 0.05f).argbLong()) else ThemeColors(),
            light = if (ownBackground) ThemeColors(background = ColorMath.fromHsl(hue, 0.3f, 0.955f).argbLong()) else ThemeColors(),
            effect = if (random.nextInt(4) == 0) {
                listOf(SeasonEffect.SAKURA, SeasonEffect.SNOW, SeasonEffect.LEAVES, SeasonEffect.FIREFLIES)[random.nextInt(4)]
            } else {
                base.effect
            },
        ).normalized()
    }

    private const val DARK_BG = 0xFF0B0B0C.toInt()
    private const val LIGHT_BG = 0xFFF6F6F7.toInt()
}

/** Extra accents of the wizard and the colour tool: brighter than the seven classic ones. */
val ExtraAccents: List<AccentPair> = listOf(
    AccentPair("Вишня", 0xFFFF8FA3, 0xFFC2185B),
    AccentPair("Мандарин", 0xFFFFB86B, 0xFFB45309),
    AccentPair("Лимон", 0xFFF2DC6B, 0xFF7A6A00),
    AccentPair("Мята", 0xFF7EE2B8, 0xFF0F7A55),
    AccentPair("Бирюза", 0xFF6FE0F0, 0xFF007C8C),
    AccentPair("Сирень", 0xFFD7A6FF, 0xFF7B3FC4),
)
