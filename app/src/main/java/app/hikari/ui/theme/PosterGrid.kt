package app.hikari.ui.theme

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hikari.data.GridLook
import kotlin.math.roundToInt

/**
 * The columns of a poster grid. Once «Сетка и карточки» has a number of posters in a row: exactly that many across a
 * phone held upright, proportionally more on a wider screen. Before that, as always, as many [base]-wide posters of
 * «Размер карточек» as fit.
 */
@Composable
fun posterCells(base: Int): GridCells {
    val look = HikariLook.grid
    if (look.columns <= 0) return GridCells.Adaptive(cardWidth(base))
    val reference = uprightRowWidth(look.edge)
    return remember(look.columns, reference) { PosterCells(look.columns, reference) }
}

/** A grid row on this phone held upright, in px: the short side of the screen without the edges of the grid. */
@Composable
fun uprightRowWidth(edge: Int): Int {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    // The size of the screen is in real dp; the edges are in the dp of the interface scale.
    val side = minOf(configuration.screenWidthDp, configuration.screenHeightDp) * configuration.densityDpi / 160f
    if (side <= 0f) return 0
    return (side - 2 * with(density) { edge.dp.toPx() }).roundToInt().coerceAtLeast(1)
}

/** [GridLook.columnsFor] as grid cells; equal for the same numbers, so a grid is not measured anew for nothing. */
@Stable
private class PosterCells(private val columns: Int, private val reference: Int) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> =
        GridLook.cells(availableSize, GridLook.columnsFor(columns, availableSize, reference), spacing)

    override fun equals(other: Any?): Boolean = other is PosterCells && other.columns == columns && other.reference == reference

    override fun hashCode(): Int = 31 * columns + reference
}

/** «Сетка и карточки»: between the posters of a row. */
fun gridGapX(): Dp = HikariLook.grid.gapX.dp

/** «Сетка и карточки»: between the rows of posters. */
fun gridGapY(): Dp = HikariLook.grid.gapY.dp

/** «Сетка и карточки»: from the edges of the screen to the posters; the rows inside a grid bleed by it. */
fun gridEdge(): Dp = HikariLook.grid.edge.dp

/** A card of a row that scrolls sideways, usually [dp] wide, in the size of «Полки». */
fun shelfWidth(dp: Int): Dp = (dp * HikariLook.grid.shelf).dp

/** The corner radius of the posters: their own from «Сетка и карточки», else the roundness of the theme. */
fun posterCorner(look: GridLook = HikariLook.grid): Dp = look.radius?.dp ?: corner(14)

/** The radius [posterCorner] gives without a radius of its own, in whole dp. */
fun themePosterRadius(): Int = (14 * HikariLook.cornerScale).roundToInt()
