package app.hikari

import app.hikari.data.AppSettings
import app.hikari.data.AppTheme
import app.hikari.data.DetailsHeader
import app.hikari.data.DetailsLook
import app.hikari.data.EpisodeNames
import app.hikari.data.EpisodeStyle
import app.hikari.data.FilterPlacement
import app.hikari.data.GridLook
import app.hikari.data.HomeSection
import app.hikari.data.Motion
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.data.PosterCaption
import app.hikari.data.SeasonEffect
import app.hikari.data.StudioLook
import app.hikari.data.ThemeFont
import app.hikari.data.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** «Сбросить всё» in the theme studio: every part of the look as on the first start, not only the colours. */
class ThemeResetTest {
    /** A look changed everywhere the studio reaches. */
    private val changed = AppSettings(
        themeMode = ThemeMode.LIGHT,
        amoled = true,
        theme = AppTheme(
            name = "Своя", accent = 0xFFFF0000, colorful = 0.8f, tint = 0.5f, corners = 1.6f, font = ThemeFont.MONO,
            textScale = 1.2f, uiScale = 1.1f, glass = 0.2f, glassBorder = false, effect = SeasonEffect.SNOW, motion = Motion.OFF,
        ),
        grid = GridLook(columns = 4, gapX = 2, gapY = 30, edge = 4, ratio = 1.1f, radius = 2, caption = PosterCaption.NONE, titleLines = 1, shelf = 1.4f),
        posterScore = false,
        posterSubtitle = false,
        homeSections = listOf(HomeSection.LISTING),
        navStyle = NavBarStyle.FULL,
        navLabels = NavLabels.NEVER,
        details = DetailsLook(header = DetailsHeader.PLAIN, episodes = EpisodeStyle.CARDS, episodeNames = EpisodeNames.SOURCE, tileColumns = 7),
        filterPlacement = FilterPlacement.TOP,
    )

    @Test
    fun resetAllBringsBackEverythingOfTheFirstStart() {
        val fresh = AppSettings()
        val reset = StudioLook.DEFAULT.applyTo(changed)
        assertEquals(StudioLook.of(fresh), StudioLook.of(reset))
        // Piece by piece, so a part forgotten by the reset is named.
        assertEquals(fresh.theme, reset.theme)
        assertEquals(fresh.grid, reset.grid)
        assertEquals(fresh.posterScore, reset.posterScore)
        assertEquals(fresh.posterSubtitle, reset.posterSubtitle)
        assertEquals(fresh.homeSections, reset.homeSections)
        assertEquals(fresh.navStyle, reset.navStyle)
        assertEquals(fresh.navLabels, reset.navLabels)
        assertEquals(fresh.details, reset.details)
        assertEquals(fresh.filterPlacement, reset.filterPlacement)
    }

    @Test
    fun resetAllLeavesWhatIsNotTheLook() {
        val reset = StudioLook.DEFAULT.applyTo(changed)
        // The light or dark mode is chosen on its own (the moon in the studio), as are the tabs of the bar.
        assertEquals(ThemeMode.LIGHT, reset.themeMode)
        assertEquals(true, reset.amoled)
        assertEquals(changed.tabs, reset.tabs)
    }

    @Test
    fun resetColoursKeepsTheLayout() {
        val look = StudioLook.of(changed)
        val colours = look.copy(theme = AppTheme())
        assertEquals(AppTheme(), colours.theme)
        assertEquals(look.grid, colours.grid)
        assertEquals(look.details, colours.details)
        assertNotEquals(StudioLook.DEFAULT, colours)
    }
}
