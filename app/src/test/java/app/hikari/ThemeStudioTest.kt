package app.hikari

import app.hikari.data.AppTheme
import app.hikari.ui.updates.updatesShown
import app.hikari.data.ColorMath
import app.hikari.data.EditHistory
import app.hikari.data.GridDensity
import app.hikari.data.GridLook
import app.hikari.data.HomeSection
import app.hikari.data.LookLayout
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.data.StudioLook
import app.hikari.data.AppSettings
import app.hikari.data.CoverTint
import app.hikari.data.DetailsHeader
import app.hikari.data.DetailsLook
import app.hikari.data.EpisodeStyle
import app.hikari.data.ThemeGenerator
import app.hikari.data.ThemeHistory
import app.hikari.data.ThemeIntensity
import app.hikari.data.ThemeWords
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeStudioTest {
    private val a = AppTheme()
    private val b = a.copy(corners = 0.5f)
    private val c = a.copy(corners = 1.5f)

    @Test
    fun undoAndRedoWalkTheSteps() {
        var h = ThemeHistory(a)
        assertFalse(h.canUndo)
        h = h.push(b, now = 0).push(c, now = 5_000)
        assertEquals(c, h.present)
        h = h.undo()
        assertEquals(b, h.present)
        assertTrue(h.canRedo)
        h = h.undo()
        assertEquals(a, h.present)
        assertFalse(h.canUndo)
        h = h.redo().redo()
        assertEquals(c, h.present)
        assertFalse(h.canRedo)
    }

    @Test
    fun aNewChangeDropsTheRedoSteps() {
        val h = ThemeHistory(a).push(b, now = 0).undo().push(c, now = 10_000)
        assertEquals(c, h.present)
        assertFalse(h.canRedo)
        assertEquals(a, h.undo().present)
    }

    @Test
    fun quickMovesOfOneControlAreOneStep() {
        var h = ThemeHistory(a)
        // A finger dragging over the colour square: many changes, one undo.
        for (i in 1..20) h = h.push(a.copy(tint = i / 20f), key = "pad", now = i * 50L)
        assertEquals(1f, h.present.tint)
        assertEquals(a, h.undo().present)
        // Another control, or the same one after a pause, is a new step.
        h = h.push(h.present.copy(colorful = 0.5f), key = "pad", now = 20 * 50L + EditHistory.MERGE_MS + 1)
        assertEquals(1f, h.undo().present.tint)
        h = h.push(h.present.copy(corners = 0f), key = "corners", now = 5_000)
        assertEquals(0.5f, h.undo().present.colorful)
    }

    @Test
    fun theSameThemeIsNoStep() {
        val h = ThemeHistory(a).push(a)
        assertFalse(h.canUndo)
    }

    @Test
    fun historyIsBounded() {
        var h = ThemeHistory(a)
        repeat(EditHistory.MAX + 20) { i -> h = h.push(a.copy(tint = (i % 2) * 0.5f + i / 1000f), now = i * 10_000L) }
        assertEquals(EditHistory.MAX, h.past.size)
    }

    @Test
    fun wordsInsteadOfPercents() {
        assertEquals("Мягкие", ThemeWords.corners[ThemeWords.nearest(ThemeWords.corners, 1f)].title)
        assertEquals("Острые", ThemeWords.corners[ThemeWords.nearest(ThemeWords.corners, 0.1f)].title)
        assertEquals("Матовое", ThemeWords.glass[ThemeWords.nearest(ThemeWords.glass, AppTheme.DEFAULT_GLASS)].title)
        assertEquals("Спокойные кнопки", ThemeWords.colorful(0f))
        assertEquals("Сочные кнопки", ThemeWords.colorful(1f))
        assertEquals("нейтральный фон", ThemeWords.tint(0f))
        assertEquals(ThemeIntensity.CALM, ThemeIntensity.of(AppTheme()))
        assertEquals(ThemeIntensity.JUICY, ThemeIntensity.of(AppTheme(colorful = 1f, tint = 0.8f)))
        // Every step of the words is a value the theme keeps as it is.
        for (s in ThemeWords.corners + ThemeWords.glass + ThemeWords.textScale + ThemeWords.uiScale) {
            assertTrue(s.title, s.value in 0f..2f)
        }
        val t = AppTheme(textScale = ThemeWords.textScale.last().value, uiScale = ThemeWords.uiScale.first().value)
        assertEquals(t, t.normalized())
    }

    @Test
    fun accentPairIsReadableInBothModes() {
        for (hue in 0 until 360 step 15) {
            for (l in listOf(0.1f, 0.5f, 0.95f)) {
                val (dark, light) = ThemeGenerator.accentPair(ColorMath.fromHsl(hue.toFloat(), 0.7f, l))
                assertTrue(ColorMath.contrast(dark.toInt(), 0xFF0B0B0C.toInt()) >= 6.0)
                assertTrue(ColorMath.contrast(light.toInt(), 0xFFF6F6F7.toInt()) >= 4.5)
            }
        }
    }

    @Test
    fun randomThemesAreValidAndDiffer() {
        val random = Random(42)
        val themes = (1..50).map { ThemeGenerator.random(random) }
        for (t in themes) {
            assertEquals(t, t.normalized())
            assertTrue(t.name.isNotBlank())
            assertFalse(t.wallpaper)
        }
        assertTrue(themes.map { it.accent }.distinct().size > 40)
    }

    @Test
    fun themeFromPictureColours() {
        val blueNight = listOf(0xFF3A6FF0.toInt(), 0xFF7FA6FF.toInt(), 0xFF0A1330.toInt())
        val t = ThemeGenerator.fromColors(blueNight, "По «Ночи»", AppTheme(corners = 1.5f))
        assertNotNull(t)
        t!!
        assertEquals("По «Ночи»", t.name)
        assertEquals(1.5f, t.corners)
        // Blue accent, and the dark background is a deep blue, not grey.
        val hue = ColorMath.toHsl(t.accent.toInt())[0]
        assertTrue("hue $hue", hue in 200f..240f)
        val bg = ColorMath.toHsl(t.dark.background!!.toInt())
        assertTrue(bg[2] < 0.1f)
        assertTrue(bg[0] in 200f..250f)
        assertEquals(t, t.normalized())
        assertNull(ThemeGenerator.fromColors(emptyList(), "x"))
        // A grey picture gives a calm theme.
        val grey = ThemeGenerator.fromColors(listOf(0xFF808080.toInt(), 0xFF202020.toInt()), "Серое")!!
        assertTrue(grey.colorful < 0.5f)
    }

    @Test
    fun studioLookCarriesTheThemeAndTheLayout() {
        val settings = AppSettings(
            grid = GridLook(columns = 4),
            posterScore = false,
            homeSections = listOf(HomeSection.LISTING),
            navStyle = NavBarStyle.FULL,
        )
        val look = StudioLook.of(settings)
        assertEquals(4, look.grid.columns)
        assertFalse(look.posterScore)
        assertEquals(listOf(HomeSection.LISTING), look.home)
        assertEquals(settings, look.applyTo(settings))
        // One undo steps back over a change of the grid as over a change of the theme.
        var h = EditHistory(look)
        h = h.push(look.copy(grid = look.grid.copy(columns = 2)), now = 0)
        h = h.push(h.present.copy(theme = AppTheme(corners = 0f)), now = 10_000)
        assertEquals(2, h.undo().present.grid.columns)
        assertEquals(look, h.undo().undo().present)
    }

    @Test
    fun aSavedLayoutGoesOverTheLook() {
        val look = StudioLook(AppTheme())
        val layout = LookLayout(grid = GridLook(columns = 5), navStyle = "FULL", navLabels = "NEVER", home = "LISTING", posterSubtitle = false)
        val next = look.withLayout(layout)
        assertEquals(5, next.grid.columns)
        assertEquals(NavBarStyle.FULL, next.navStyle)
        assertEquals(NavLabels.NEVER, next.navLabels)
        assertEquals(listOf(HomeSection.LISTING), next.home)
        assertFalse(next.posterSubtitle)
        assertTrue(next.posterScore)
        assertEquals(look, look.withLayout(null))
        // Unknown names from another version leave the bar as it was.
        assertEquals(NavBarStyle.FLOATING, look.withLayout(LookLayout(navStyle = "ROUND")).navStyle)
    }

    @Test
    fun gridDensityInWords() {
        assertEquals(GridDensity.NORMAL, GridDensity.of(GridLook()))
        for (d in GridDensity.entries) {
            val g = d.applyTo(GridLook(columns = 3))
            assertEquals(d, GridDensity.of(g))
            assertEquals(g, g.normalized())
            assertEquals(3, g.columns)
        }
    }

    @Test
    fun animePageKeepsTheOldCoverSwitch() {
        // Nothing stored: the old «Оттенок из обложки» decides — on now paints the whole page, off stays off.
        assertEquals(CoverTint.FULL, DetailsLook.decode(null, coverAccent = true).cover)
        assertEquals(CoverTint.FULL, DetailsLook.decode(null, coverAccent = null).cover)
        assertEquals(CoverTint.OFF, DetailsLook.decode(null, coverAccent = false).cover)
        val look = DetailsLook(header = DetailsHeader.PLAIN, episodes = EpisodeStyle.GRID, descriptionLines = 0, cover = CoverTint.ACCENT)
        assertEquals(look, DetailsLook.decode(look.encode(), coverAccent = false))
        // A broken value is the default page; out-of-range lines are brought back.
        assertEquals(DetailsLook(), DetailsLook.decode("{oops", coverAccent = true))
        assertEquals(12, DetailsLook(descriptionLines = 99).normalized().descriptionLines)
        // The page is part of the studio look: one undo brings it back.
        val s = StudioLook(AppTheme())
        val h = EditHistory(s).push(s.copy(details = look))
        assertEquals(DetailsLook(), h.undo().present.details)
        assertEquals(look, s.copy(details = look).applyTo(AppSettings()).details)
    }

    @Test
    fun animePageSizesStayInRange() {
        val wild = DetailsLook(posterScale = 9f, titleScale = Float.NaN, bannerDim = -3f, tileColumns = 40)
        val n = wild.normalized()
        assertEquals(1.4f, n.posterScale)
        assertEquals(1f, n.titleScale)
        assertEquals(0.4f, n.bannerDim)
        assertEquals(DetailsLook.MAX_TILES, n.tileColumns)
        assertEquals(n, DetailsLook.decode(wild.encode(), coverAccent = true))
        // A page saved before these knobs reads with their defaults.
        assertEquals(DetailsLook(header = DetailsHeader.PLAIN), DetailsLook.decode("""{"header":"PLAIN"}""", coverAccent = true))
    }

    @Test
    fun updatesSearchAndUnseen() {
        val ep = { id: Long, seen: Boolean -> app.hikari.data.db.EpisodeEntity(id = id, animeId = 1, url = "", name = "", seen = seen) }
        fun group(title: String, seen: Boolean) = app.hikari.updates.UpdateGroup(1, title, null, 1, 1, listOf(ep(title.length.toLong(), seen)), 0)
        val days = listOf(
            app.hikari.updates.UpdateDay("Сегодня", listOf(group("Фрирен", false), group("Магическая битва", true))),
            app.hikari.updates.UpdateDay("Вчера", listOf(group("Дандадан", true))),
        )
        assertEquals(days, days.updatesShown("", false))
        assertEquals(listOf("Фрирен"), days.updatesShownTitles("фри", false))
        assertEquals(listOf("Фрирен"), days.updatesShownTitles("", true))
        assertEquals(emptyList<String>(), days.updatesShownTitles("нет такого", false))
    }

    private fun List<app.hikari.updates.UpdateDay>.updatesShownTitles(q: String, unseen: Boolean) =
        updatesShown(q, unseen).flatMap { d -> d.groups.map { it.title } }
}
