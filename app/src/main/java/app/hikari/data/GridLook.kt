package app.hikari.data

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/** Where the title of a poster goes. */
@Serializable
enum class PosterCaption(val title: String) {
    BELOW("Под постером"),
    OVER("На постере"),
    NONE("Без названия"),
}

/**
 * The poster grids («Сетка и карточки»): how many posters a row holds, the gaps and the edges, the shape of a poster
 * and where its title goes, the size of the rows that scroll sideways. The default is exactly the grid Hikari always
 * had, so an untouched setting changes nothing.
 */
@Serializable
data class GridLook(
    /** Posters in a row of a phone held upright, [MIN_COLUMNS]..[MAX_COLUMNS]; 0 — as many as «Размер карточек» lets fit. */
    val columns: Int = 0,
    /** Between the posters of a row, dp. */
    val gapX: Int = 12,
    /** Between the rows, dp. */
    val gapY: Int = 16,
    /** From the edges of the screen to the posters, dp. */
    val edge: Int = 16,
    /** Height of a poster to its width: 1.5 is 2:3, a film poster. */
    val ratio: Float = DEFAULT_RATIO,
    /** Corner radius of the posters, dp; null — «Скругление углов» of the theme. */
    val radius: Int? = null,
    /** Where the title of a poster goes. */
    val caption: PosterCaption = PosterCaption.BELOW,
    /** Lines of the title. */
    val titleLines: Int = 2,
    /** The posters and «Продолжить» cards of the rows that scroll sideways, to their usual size. */
    val shelf: Float = 1f,
) {
    /** Every value in its range: a saved look or an older version can hold anything. */
    fun normalized(): GridLook = GridLook(
        columns = if (columns <= 0) 0 else columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS),
        gapX = gapX.coerceIn(0, MAX_GAP),
        gapY = gapY.coerceIn(0, MAX_GAP),
        edge = edge.coerceIn(0, MAX_EDGE),
        ratio = if (ratio.isFinite()) ratio.coerceIn(MIN_RATIO, MAX_RATIO) else DEFAULT_RATIO,
        radius = radius?.coerceIn(0, MAX_RADIUS),
        caption = caption,
        titleLines = titleLines.coerceIn(1, MAX_LINES),
        shelf = if (shelf.isFinite()) shelf.coerceIn(MIN_SHELF, MAX_SHELF) else 1f,
    )

    fun encode(): String = ThemeCodes.json.encodeToString(serializer(), normalized())

    companion object {
        const val MIN_COLUMNS = 2
        const val MAX_COLUMNS = 6
        const val MAX_GAP = 40
        const val MAX_EDGE = 40
        const val MAX_RADIUS = 32
        const val MAX_LINES = 3
        const val DEFAULT_RATIO = 1.5f
        const val MIN_RATIO = 1f
        const val MAX_RATIO = 1.8f
        const val MIN_SHELF = 0.7f
        const val MAX_SHELF = 1.5f

        /** How close a dragged shape has to come to one of [SHAPES] to take it. */
        const val SNAP = 0.04f

        /** The usual shapes of a poster, height to width, with their names (width : height). */
        val SHAPES: List<Pair<Float, String>> = listOf(
            1f to "1:1",
            1.25f to "4:5",
            4f / 3f to "3:4",
            1.5f to "2:3",
            16f / 9f to "9:16",
        )

        /** The stored grid; nothing, a broken or an unknown value — the grid Hikari always had. */
        fun decode(raw: String?): GridLook {
            if (raw.isNullOrBlank()) return GridLook()
            return runCatching { ThemeCodes.json.decodeFromString(serializer(), raw) }.getOrNull()?.normalized() ?: GridLook()
        }

        /**
         * Posters in a row [available] px wide when [columns] fill the row of a phone held upright, [reference] px
         * wide: as many there and in a narrower row, proportionally more in a wider one (landscape, a tablet), so the
         * posters keep about their size.
         */
        fun columnsFor(columns: Int, available: Int, reference: Int): Int {
            val n = columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS)
            if (reference <= 0 || available <= reference) return n
            return (n * available.toDouble() / reference).roundToInt().coerceIn(n, n * 3)
        }

        /** Widths of [count] cells in a row [available] px wide with [spacing] between them; the pixels left go to the first. */
        fun cells(available: Int, count: Int, spacing: Int): List<Int> {
            val n = max(count, 1)
            val room = max(available - spacing * (n - 1), 0)
            val slot = room / n
            val rest = room % n
            return List(n) { slot + if (it < rest) 1 else 0 }
        }

        /** The width of a poster when [count] of them with [gap] between share a row [available] wide. */
        fun tileWidth(available: Float, count: Int, gap: Float): Float {
            val n = max(count, 1)
            return max((available - gap * (n - 1)) / n, 0f)
        }

        /** How many posters about [tile] wide fit a row [available] wide with [gap] between them, in the editor's range. */
        fun columnsForTile(available: Float, tile: Float, gap: Float): Int {
            if (tile + gap <= 0f) return MAX_COLUMNS
            return ((available + gap) / (tile + gap)).roundToInt().coerceIn(MIN_COLUMNS, MAX_COLUMNS)
        }

        /** The adaptive grid of Compose in numbers: as many cells at least [minCell] wide as fit, one at the least. */
        fun autoColumns(available: Int, minCell: Int, spacing: Int): Int =
            if (minCell + spacing <= 0) 1 else max((available + spacing) / (minCell + spacing), 1)

        /** The nearest of [SHAPES] when [ratio] is that close to it, else [ratio] to two decimals. */
        fun snapRatio(ratio: Float, snap: Float = SNAP): Float {
            val near = SHAPES.minBy { abs(it.first - ratio) }
            return if (abs(near.first - ratio) <= snap) near.first else (ratio * 100).roundToInt() / 100f
        }

        /** «2:3» for one of [SHAPES], «1:1,42» for any other shape. */
        fun ratioName(ratio: Float): String =
            SHAPES.firstOrNull { abs(it.first - ratio) < 0.005f }?.second
                ?: ("1:" + String.format(Locale.ROOT, "%.2f", ratio).trimEnd('0').trimEnd('.').replace('.', ','))
    }
}
