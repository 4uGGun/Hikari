package app.hikari

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.data.AppSettings
import app.hikari.data.SavedLook
import app.hikari.data.ThemeMode
import app.hikari.data.ThemePresets
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.settings.ColorFocus
import app.hikari.ui.settings.ColorSlot
import app.hikari.ui.settings.StudioSection
import app.hikari.data.GridLook
import app.hikari.data.PlayPlace
import app.hikari.ui.favorites.FavoritesContent
import app.hikari.ui.favorites.FavoritesState
import app.hikari.data.StudioPlace
import app.hikari.data.ActionsPlace
import app.hikari.ui.settings.PageCustomizeSheet
import app.hikari.data.FilterPlacement
import app.hikari.data.HomeSection
import app.hikari.ui.home.HomeContent
import app.hikari.ui.home.HomePage
import app.hikari.ui.home.HomeState
import app.hikari.ui.home.HomeTopBar
import app.hikari.ui.home.FeedState
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import app.hikari.data.CoverTint
import app.hikari.data.DetailsHeader
import app.hikari.data.DetailsLook
import app.hikari.data.DetailsOrder
import app.hikari.data.EpisodeStyle
import app.hikari.ui.details.DetailsContent
import app.hikari.ui.details.DetailsState
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.data.PosterCaption
import app.hikari.ui.settings.StudioTarget
import app.hikari.ui.settings.ThemeStudioContent
import app.hikari.ui.settings.ThemeWizard
import com.github.takahirom.roborazzi.captureScreenRoboImage
import app.hikari.ui.theme.HikariTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The theme studio: every tool, a tap on the preview, both modes side by side. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class StudioScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val sakura = AppSettings(theme = ThemePresets[1])

    private fun shoot(name: String, settings: AppSettings = AppSettings(), content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(settings) {
                CompositionLocalProvider(LocalSnackbar provides remember { SnackbarHostState() }) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(900)
        compose.onRoot().captureRoboImage("build/screenshots/20_$name.png")
    }

    @Composable
    private fun Studio(
        settings: AppSettings,
        section: StudioSection = StudioSection.READY,
        target: StudioTarget? = null,
        editing: ColorFocus? = null,
    ) = ThemeStudioContent(settings, null, onBack = {}, initialSection = section, initialEditing = editing, initialTarget = target)

    @Test
    fun ready() = shoot("studio_ready", sakura) { Studio(sakura) }

    @Test
    fun accent() = shoot("studio_accent") { Studio(AppSettings(), StudioSection.ACCENT) }

    @Test
    fun tapOnButton() = shoot("studio_tap_button", sakura) {
        Studio(sakura, StudioSection.COLORS, target = StudioTarget.BUTTON, editing = ColorFocus.Slot(ColorSlot.CTA))
    }

    @Test
    fun intensity() {
        val s = AppSettings(theme = ThemePresets[4], themeMode = ThemeMode.LIGHT)
        shoot("studio_intensity", s) { Studio(s, StudioSection.INTENSITY) }
    }

    @Test
    fun glass() {
        val s = AppSettings(theme = ThemePresets[2])
        shoot("studio_glass", s) { Studio(s, StudioSection.GLASS, target = StudioTarget.GLASS) }
    }

    @Test
    fun font() {
        val s = AppSettings(theme = ThemePresets[3], themeMode = ThemeMode.LIGHT)
        shoot("studio_font", s) { Studio(s, StudioSection.FONT) }
    }

    @Test
    fun effects() = shoot("studio_effects", sakura) { Studio(sakura, StudioSection.EFFECTS) }

    @Test
    fun posters() {
        val s = sakura.copy(grid = GridLook(columns = 4, caption = PosterCaption.OVER, ratio = 1.25f))
        shoot("studio_posters", s) { Studio(s, StudioSection.POSTERS) }
    }

    @Test
    fun caption() {
        val s = sakura.copy(grid = GridLook(titleLines = 1))
        shoot("studio_caption", s) { Studio(s, StudioSection.CAPTION) }
    }

    @Test
    fun spacing() {
        val s = sakura.copy(grid = GridLook(gapX = 20, gapY = 8, edge = 24, columns = 2))
        shoot("studio_spacing", s) { Studio(s, StudioSection.SPACING, target = StudioTarget.POSTER) }
    }

    @Test
    fun accentPicker() = shoot("studio_accent_picker") { Studio(AppSettings(), StudioSection.ACCENT, editing = ColorFocus.Accent) }

    @Test
    fun backgroundPicker() = shoot("studio_background_picker") {
        Studio(AppSettings(), StudioSection.COLORS, editing = ColorFocus.Slot(ColorSlot.BACKGROUND))
    }

    @Test
    fun grid() = shoot("studio_grid", sakura) { Studio(sakura, StudioSection.GRID) }

    @Test
    fun bar() {
        val s = sakura.copy(navStyle = NavBarStyle.FULL, navLabels = NavLabels.SELECTED)
        shoot("studio_bar", s) { Studio(s, StudioSection.BAR, target = StudioTarget.GLASS) }
    }

    @Test
    fun home() {
        val s = sakura.copy(homeSections = listOf(HomeSection.LISTING, HomeSection.CONTINUE))
        shoot("studio_home_rows", s) { Studio(s, StudioSection.HOME) }
    }

    @Test
    fun mine() {
        val s = sakura.copy(savedLooks = listOf(SavedLook("Моя ночь", ThemePresets[4])))
        shoot("studio_mine", s) { Studio(s, StudioSection.MINE) }
    }

    @Test
    fun pageHeader() {
        val s = sakura.copy(details = DetailsLook(header = DetailsHeader.CENTER))
        shoot("studio_page_header", s) { Studio(s, StudioSection.PAGE_HEADER) }
    }

    @Test
    fun pageEpisodes() {
        val s = sakura.copy(details = DetailsLook(episodes = EpisodeStyle.GRID))
        shoot("studio_page_episodes", s) { Studio(s, StudioSection.PAGE_EPISODES) }
    }

    @Test
    fun pageEpisodeNames() {
        val s = sakura.copy(details = DetailsLook(episodes = EpisodeStyle.ROWS))
        shoot("studio_page_episode_names", s) { Studio(s, StudioSection.PAGE_EPISODES) }
    }

    @Test
    fun pageCover() {
        val s = sakura.copy(details = DetailsLook(cover = CoverTint.FULL, header = DetailsHeader.SHARP))
        shoot("studio_page_cover", s) { Studio(s, StudioSection.PAGE_COVER) }
    }

    @Test
    fun pageOrder() {
        val s = sakura.copy(details = DetailsLook(order = DetailsOrder.EPISODES_FIRST, header = DetailsHeader.PLAIN, episodes = EpisodeStyle.CARDS))
        shoot("studio_page_order", s) { Studio(s, StudioSection.PAGE_ORDER) }
    }

    /** The real anime page in every style: the studio and the page draw the same parts. */
    private fun page(name: String, look: DetailsLook) = shoot(name, sakura) {
        val episodes = Samples.episodes()
        DetailsContent(
            onCustomize = {},
            state = DetailsState(loaded = true, anime = Samples.anime(0), episodes = episodes, sourceName = "Kitsune · RU", target = episodes[4], seenCount = 4),
            onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> }, onPreviousSeen = {}, onMarkAll = {},
            onSort = {}, onSeason = {}, onWebView = {}, onShare = {}, onSearch = {}, onCoverBitmap = {},
            look = look,
        )
    }

    @Test
    fun realPageCenter() = page("page_center_grid", DetailsLook(header = DetailsHeader.CENTER, episodes = EpisodeStyle.GRID, order = DetailsOrder.EPISODES_FIRST))

    @Test
    fun realPagePlain() = page("page_plain_compact", DetailsLook(header = DetailsHeader.PLAIN, episodes = EpisodeStyle.COMPACT, order = DetailsOrder.EPISODES_FIRST))

    @Test
    fun realPageCards() = page("page_sharp_cards", DetailsLook(header = DetailsHeader.SHARP, episodes = EpisodeStyle.CARDS, order = DetailsOrder.EPISODES_FIRST, genres = false))

    @Test
    fun filters() {
        val s = sakura.copy(filterPlacement = FilterPlacement.FLOATING)
        shoot("studio_filters", s) { Studio(s, StudioSection.FILTERS) }
    }

    private fun homeShot(name: String, placement: FilterPlacement, sections: List<HomeSection>) {
        val s = sakura.copy(filterPlacement = placement)
        shoot(name, s) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                HomeTopBar(page = HomePage.FEED, onPage = {}, onSearch = {}, filterCount = 2.takeIf { placement == FilterPlacement.TOP })
                Box(Modifier.weight(1f)) {
                    HomeContent(
                        state = HomeState(feed = FeedState(items = Samples.catalogFeed(), page = 1, hasNext = true)),
                        onOpen = {}, onOpenAnime = {}, onPlay = {}, onListing = {}, onFilter = {}, onLoadMore = {}, onRetry = {}, onOpenSettings = {},
                        sections = sections,
                        filters = placement,
                    )
                }
            }
        }
    }

    @Test
    fun homeFloatingFilters() = homeShot("home_floating_filters", FilterPlacement.FLOATING, listOf(HomeSection.CONTINUE))

    @Test
    fun homeTopFilters() = homeShot("home_top_filters", FilterPlacement.TOP, HomeSection.DEFAULT)

    @Test
    fun pageFloatingPlay() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(sakura) {
                val episodes = Samples.episodes()
                DetailsContent(
                    state = DetailsState(loaded = true, anime = Samples.anime(0), episodes = episodes, sourceName = "Kitsune · RU", target = episodes[4], seenCount = 4),
                    onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> }, onPreviousSeen = {}, onMarkAll = {},
                    onSort = {}, onSeason = {}, onWebView = {}, onShare = {}, onSearch = {}, onCoverBitmap = {},
                    look = DetailsLook(),
                )
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(8)
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screenshots/20_page_floating_play.png")
    }

    @Test
    fun realPageTopMenu() = page(
        "page_top_menu_big",
        DetailsLook(posterScale = 1.2f, titleScale = 1.2f, studio = StudioPlace.UNDER_TITLE, bannerDim = 1.45f, actions = ActionsPlace.TOP, dimSeen = false, episodeMeta = false),
    )

    @Test
    fun pageTitleStep() {
        val s = sakura.copy(details = DetailsLook(posterScale = 0.8f, studio = StudioPlace.UNDER_TITLE))
        shoot("studio_page_title", s) { Studio(s, StudioSection.PAGE_TITLE) }
    }

    @Test
    fun pageButtonsStep() {
        val s = sakura.copy(details = DetailsLook(actions = ActionsPlace.IN_PAGE))
        shoot("studio_page_buttons", s) { Studio(s, StudioSection.PAGE_BUTTONS) }
    }

    @Test
    fun customizeSheet() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(sakura) {
                val episodes = Samples.episodes()
                val look = DetailsLook(header = DetailsHeader.CENTER)
                DetailsContent(
                    state = DetailsState(loaded = true, anime = Samples.anime(0), episodes = episodes, sourceName = "Kitsune · RU", target = episodes[4], seenCount = 4),
                    onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> }, onPreviousSeen = {}, onMarkAll = {},
                    onSort = {}, onSeason = {}, onWebView = {}, onShare = {}, onSearch = {}, onCoverBitmap = {},
                    look = look,
                    onCustomize = {},
                )
                PageCustomizeSheet(sakura, look, onChange = {}, onOpenStudio = {}, onDismiss = {})
            }
        }
        compose.mainClock.advanceTimeBy(1500)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(800)
        captureScreenRoboImage("build/screenshots/20_page_customize_sheet.png")
    }

    @Test
    fun realPageCompact() = page("page_compact_new", DetailsLook(episodes = EpisodeStyle.COMPACT, order = DetailsOrder.EPISODES_FIRST, header = DetailsHeader.PLAIN))

    @Test
    fun studioCategories() {
        val s = sakura
        shoot("studio_categories_page", s) { Studio(s, StudioSection.PAGE_EPISODES) }
    }

    @Test
    fun floatingPlayCorner() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(sakura) {
                val episodes = Samples.episodes()
                DetailsContent(
                    state = DetailsState(loaded = true, anime = Samples.anime(0), episodes = episodes, sourceName = "Kitsune · RU", target = episodes[4], seenCount = 4),
                    onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> }, onPreviousSeen = {}, onMarkAll = {},
                    onSort = {}, onSeason = {}, onWebView = {}, onShare = {}, onSearch = {}, onCoverBitmap = {},
                    look = DetailsLook(playPlace = PlayPlace.END, episodes = EpisodeStyle.CARDS),
                )
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(7)
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screenshots/20_page_play_corner_cards.png")
    }

    @Test
    fun libraryMyScores() = shoot("library_my_scores", sakura) {
        val items = Samples.library()
        FavoritesContent(
            state = FavoritesState(loading = false, items = items, total = items.size),
            onOpenAnime = {}, onOpenHome = {}, onUpdate = {}, onFilter = {}, onSort = {},
            myScores = items.take(3).mapIndexed { i, it -> it.anime.id to (9 - i) }.toMap(),
        )
    }

    @Test
    fun scoreInStar() = shoot("page_score_in_star", sakura) {
        val episodes = Samples.episodes()
        DetailsContent(
            state = DetailsState(loaded = true, anime = Samples.anime(0).copy(favorite = true), episodes = episodes, sourceName = "Kitsune · RU", target = episodes[4], seenCount = 4),
            onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> }, onPreviousSeen = {}, onMarkAll = {},
            onSort = {}, onSeason = {}, onWebView = {}, onShare = {}, onSearch = {}, onCoverBitmap = {},
            rate = app.hikari.ui.details.RateState(score = 8, inList = true),
            look = DetailsLook(header = DetailsHeader.PLAIN),
            onCustomize = {},
        )
    }

    @Test
    fun wizard() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(sakura) { ThemeWizard(ThemePresets[1], sakura, dark = true, onDone = { _, _ -> }, onDismiss = {}) }
        }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        captureScreenRoboImage("build/screenshots/20_studio_wizard.png")
    }
}
