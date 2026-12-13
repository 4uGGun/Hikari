package app.hikari

import app.hikari.data.AppTheme
import app.hikari.data.GridLook
import app.hikari.data.LookLayout
import app.hikari.data.PosterCaption
import app.hikari.data.SavedLook
import app.hikari.data.SavedLooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The grid of «Сетка и карточки»: its numbers, how they are kept and the sizes worked out of them. */
class GridLookTest {
    @Test
    fun theDefaultIsTheGridAsItWas() {
        val g = GridLook()
        assertEquals(0, g.columns)
        assertEquals(12, g.gapX)
        assertEquals(16, g.gapY)
        assertEquals(16, g.edge)
        assertEquals(1.5f, g.ratio, 0f)
        assertNull(g.radius)
        assertEquals(PosterCaption.BELOW, g.caption)
        assertEquals(2, g.titleLines)
        assertEquals(1f, g.shelf, 0f)
        assertEquals(g, g.normalized())
    }

    @Test
    fun valuesAreKeptInRange() {
        val g = GridLook(columns = 1, gapX = -5, gapY = 99, edge = 100, ratio = Float.NaN, radius = 99, titleLines = 0, shelf = 5f)
            .normalized()
        assertEquals(GridLook.MIN_COLUMNS, g.columns)
        assertEquals(0, g.gapX)
        assertEquals(GridLook.MAX_GAP, g.gapY)
        assertEquals(GridLook.MAX_EDGE, g.edge)
        assertEquals(GridLook.DEFAULT_RATIO, g.ratio, 0f)
        assertEquals(GridLook.MAX_RADIUS, g.radius)
        assertEquals(1, g.titleLines)
        assertEquals(GridLook.MAX_SHELF, g.shelf, 0f)
        assertEquals(0, GridLook(columns = -3).normalized().columns)
        assertEquals(GridLook.MAX_COLUMNS, GridLook(columns = 9).normalized().columns)
        assertEquals(GridLook.MAX_RATIO, GridLook(ratio = 3f).normalized().ratio, 0f)
        assertEquals(1f, GridLook(shelf = Float.NaN).normalized().shelf, 0f)
    }

    @Test
    fun aGridIsKeptAsShortJson() {
        assertEquals("{}", GridLook().encode())
        val g = GridLook(
            columns = 4, gapX = 6, gapY = 10, edge = 8, ratio = 1.25f, radius = 4,
            caption = PosterCaption.OVER, titleLines = 1, shelf = 1.2f,
        )
        assertEquals(g, GridLook.decode(g.encode()))
        assertEquals(GridLook(), GridLook.decode(null))
        assertEquals(GridLook(), GridLook.decode(" "))
        assertEquals(GridLook(), GridLook.decode("not json"))
        val odd = GridLook.decode("""{"columns":12,"gapX":-4,"ratio":9,"caption":"SIDEWAYS","extra":1}""")
        assertEquals(GridLook.MAX_COLUMNS, odd.columns)
        assertEquals(0, odd.gapX)
        assertEquals(GridLook.MAX_RATIO, odd.ratio, 0f)
        assertEquals(PosterCaption.BELOW, odd.caption)
    }

    @Test
    fun columnsFollowTheWidthOfTheScreen() {
        assertEquals(3, GridLook.columnsFor(3, 1000, 1000))
        assertEquals(3, GridLook.columnsFor(3, 800, 1000))
        assertEquals(6, GridLook.columnsFor(3, 2100, 1000))
        assertEquals(6, GridLook.columnsFor(4, 1500, 1000))
        assertEquals(9, GridLook.columnsFor(3, 9000, 1000))
        assertEquals(4, GridLook.columnsFor(4, 1500, 0))
        assertEquals(GridLook.MIN_COLUMNS, GridLook.columnsFor(1, 500, 1000))
    }

    @Test
    fun theRowIsSharedOut() {
        assertEquals(listOf(326, 325, 325), GridLook.cells(1000, 3, 12))
        assertEquals(listOf(0, 0, 0), GridLook.cells(10, 3, 12))
        assertEquals(listOf(100), GridLook.cells(100, 0, 12))
        for (n in GridLook.MIN_COLUMNS..GridLook.MAX_COLUMNS) {
            val tile = GridLook.tileWidth(380f, n, 12f)
            assertEquals(n, GridLook.columnsForTile(380f, tile, 12f))
        }
        assertEquals(GridLook.MIN_COLUMNS, GridLook.columnsForTile(380f, 400f, 12f))
        assertEquals(GridLook.MAX_COLUMNS, GridLook.columnsForTile(380f, 10f, 12f))
        assertEquals(GridLook.MAX_COLUMNS, GridLook.columnsForTile(380f, 0f, 0f))
        assertEquals(0f, GridLook.tileWidth(10f, 3, 12f), 0f)
        assertEquals(3, GridLook.autoColumns(380, 108, 12))
        assertEquals(1, GridLook.autoColumns(100, 400, 12))
        assertEquals(1, GridLook.autoColumns(100, 0, 0))
    }

    @Test
    fun shapesSnapAndHaveNames() {
        assertEquals(1.5f, GridLook.snapRatio(1.47f), 0f)
        assertEquals(4f / 3f, GridLook.snapRatio(1.36f), 0f)
        assertEquals(1.42f, GridLook.snapRatio(1.42f), 0.0001f)
        assertEquals("2:3", GridLook.ratioName(1.5f))
        assertEquals("1:1", GridLook.ratioName(1f))
        assertEquals("9:16", GridLook.ratioName(16f / 9f))
        assertEquals("1:1,42", GridLook.ratioName(1.42f))
        assertEquals("1:1,6", GridLook.ratioName(1.6f))
    }

    @Test
    fun aSavedLookKeepsItsGrid() {
        val grid = GridLook(columns = 4, caption = PosterCaption.NONE)
        val saved = SavedLooks.decode(
            SavedLooks.encode(listOf(SavedLook(name = "Моя", theme = AppTheme(), layout = LookLayout(grid = grid)))),
        )
        assertEquals(grid, saved.single().layout?.grid)
        val old = SavedLooks.decode(
            SavedLooks.encode(listOf(SavedLook(name = "Старая", theme = AppTheme(), layout = LookLayout(posterScore = false)))),
        )
        assertNull(old.single().layout?.grid)
    }
}
