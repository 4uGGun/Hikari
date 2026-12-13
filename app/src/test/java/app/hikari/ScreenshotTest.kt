package app.hikari

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogKind
import app.hikari.catalog.CatalogListing
import app.hikari.catalog.CatalogOrder
import app.hikari.data.AppSettings
import app.hikari.data.LibrarySort
import app.hikari.extension.AvailableExtension
import app.hikari.extension.AvailableSource
import app.hikari.extension.InstallStep
import app.hikari.extension.InstalledExtension
import app.hikari.ui.BottomNavBar
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.ui.NavBarHeight
import app.hikari.ui.bottomBarSpace
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import app.hikari.data.AppTab
import app.hikari.data.HistoryTitle
import app.hikari.data.NavBarStyle
import app.hikari.data.NavLabels
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.history.HistoryContent
import app.hikari.ui.settings.TabsEditorContent
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.browse.BrowseContent
import app.hikari.ui.browse.BrowseOptions
import app.hikari.ui.browse.GroupKeys
import app.hikari.ui.browse.ExtensionsState
import app.hikari.ui.browse.ModuleItem
import app.hikari.ui.browse.ModulesState
import app.hikari.ui.browse.ModuleRepoSection
import app.hikari.ui.browse.RepoModuleItem
import app.hikari.sora.SoraRepoEntry
import app.hikari.ui.browse.SourceItem
import app.hikari.ui.browse.SourcesState
import app.hikari.ui.details.DetailsContent
import app.hikari.ui.details.DetailsState
import app.hikari.ui.details.FinderState
import app.hikari.ui.details.FoundSource
import app.hikari.ui.details.SourcePickerContent
import app.hikari.ui.details.EpisodeSourceContent
import app.hikari.ui.details.SourceOption
import app.hikari.ui.details.SourceSearch
import app.hikari.ui.details.mergeEpisodes
import app.hikari.ui.details.preferredVariant
import app.hikari.ui.details.watchTarget
import app.hikari.ui.home.HomePage
import app.hikari.ui.home.HomeTopBar
import app.hikari.ui.favorites.FavoritesContent
import app.hikari.ui.favorites.FavoritesState
import app.hikari.ui.favorites.LibraryFilter
import app.hikari.ui.home.CatalogFilterContent
import app.hikari.ui.home.FeedState
import app.hikari.ui.home.HomeContent
import app.hikari.ui.home.HomeState
import app.hikari.player.QualityPick
import app.hikari.ui.player.HosterItem
import app.hikari.catalog.RelatedAnime
import app.hikari.ui.details.RelatedTitle
import app.hikari.ui.player.Playback
import app.hikari.ui.player.PlayerActions
import app.hikari.ui.player.PlayerPanel
import app.hikari.ui.player.PlayerScreen
import app.hikari.ui.player.PlayerState
import app.hikari.ui.search.CatalogSearch
import app.hikari.ui.search.ResultState
import app.hikari.ui.search.SearchContent
import app.hikari.ui.search.SearchState
import app.hikari.ui.search.SourceResult
import app.hikari.ui.search.TitleHit
import app.hikari.ui.search.TitleResult
import app.hikari.ui.settings.SettingsContent
import app.hikari.ui.updates.UpdatesContent
import app.hikari.ui.updates.previewDays
import app.hikari.data.db.UpdateRow
import app.hikari.catalog.CatalogStudio
import app.hikari.ui.tabs
import app.hikari.ui.theme.AccentOverride
import app.hikari.ui.theme.HikariTheme
import com.github.takahirom.roborazzi.captureRoboImage
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val OUT = "build/screenshots"

/** Bottom tabs: 0 Главная (with its «Источники» page and the search), 1 Избранное, 2 Уведомления, 3 История, 4 Другое. */
private const val TAB_HOME = 0
private const val TAB_FAVORITES = 1
private const val TAB_UPDATES = 2
private const val TAB_HISTORY = 3
private const val TAB_SETTINGS = 4

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(name: String, settle: Long = 600, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { content() }
        compose.mainClock.advanceTimeBy(settle)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(settle)
        compose.onRoot().captureRoboImage("$OUT/$name.png")
    }

    @Composable
    private fun Frame(tab: Int, settings: AppSettings = AppSettings(), content: @Composable () -> Unit) {
        HikariTheme(settings) {
            val haze = rememberHazeState()
            CompositionLocalProvider(
                LocalBottomBarPadding provides (if (tab >= 0) bottomBarSpace(settings.navStyle, 0.dp) else 16.dp),
                LocalSnackbar provides remember { SnackbarHostState() },
            ) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Box(Modifier.fillMaxSize().hazeSource(haze)) { content() }
                    if (tab >= 0) {
                        Box(Modifier.align(Alignment.BottomCenter)) { BottomNavBar(tabs(settings.tabs), tab, haze, style = settings.navStyle, labels = settings.navLabels) {} }
                    }
                }
            }
        }
    }

    /** A bottom sheet over a dimmed screen. */
    @Composable
    private fun Sheet(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.padding(top = 22.dp)) { content() }
            }
        }
    }

    private val favoriteUrls = setOf(Samples.catalog(0).url, Samples.catalog(4).url)

    private val homeState = HomeState(
        continueItems = Samples.continueItems(),
        feed = FeedState(items = Samples.catalogFeed(), page = 1, hasNext = true),
        favoriteUrls = favoriteUrls,
    )

    @Composable
    private fun home(state: HomeState) {
        Column(Modifier.fillMaxSize()) {
            HomeTopBar(page = HomePage.FEED, onPage = {}, onSearch = {})
            Box(Modifier.weight(1f)) {
                HomeContent(
                    state = state,
                    onOpen = {}, onOpenAnime = {}, onPlay = {}, onListing = {}, onFilter = {},
                    onLoadMore = {}, onRetry = {}, onOpenSettings = {},
                )
            }
        }
    }

    @Test
    fun home() = shoot("01_home") {
        Frame(TAB_HOME) { home(homeState) }
    }

    @Test
    fun homeLight() = shoot("01b_home_light") {
        Frame(TAB_HOME, AppSettings(themeMode = app.hikari.data.ThemeMode.LIGHT, accent = 2, theme = app.hikari.data.AppTheme.classic(2))) { home(homeState) }
    }

    @Test
    fun homeLoading() = shoot("01c_home_loading") {
        Frame(TAB_HOME) { home(HomeState()) }
    }

    @Test
    fun homeFiltered() = shoot("01d_home_filtered") {
        val filter = CatalogFilter(
            listing = CatalogListing.POPULAR,
            kind = CatalogKind.TV,
            genres = setOf(1, 10),
            order = CatalogOrder.RANKED,
        )
        Frame(TAB_HOME) {
            home(HomeState(filter = filter, feed = FeedState(items = Samples.catalogFeed().drop(3), page = 1, hasNext = false)))
        }
    }

    @Test
    fun homeError() = shoot("01e_home_error") {
        Frame(TAB_HOME) {
            home(HomeState(feed = FeedState(hasNext = true, error = "Shikimori недоступен: HTTP 503")))
        }
    }

    @Test
    fun catalogFilter() = shoot("01f_catalog_filter") {
        Frame(-1) {
            Sheet {
                CatalogFilterContent(
                    filter = CatalogFilter(kind = CatalogKind.TV, genres = setOf(1, 10, 22)),
                    onChange = {}, onReset = {}, onApply = {},
                )
            }
        }
    }

    private val richFilter = CatalogFilter(
        listing = CatalogListing.POPULAR,
        order = CatalogOrder.RANKED,
        statuses = setOf("released"),
        kinds = setOf("tv", "movie"),
        genres = setOf(1, 10),
        excludedGenres = setOf(4),
        yearFrom = 2012,
        yearTo = 2020,
        minScore = 7,
        episodesTo = 26,
        ratings = setOf("pg_13", "r"),
        origins = setOf("manga"),
        studio = CatalogStudio(11, "Madhouse"),
    )

    @Test
    @Config(qualifiers = "w400dp-h3400dp-xhdpi")
    fun catalogFilterFull() = shoot("01f2_catalog_filter_full") {
        Frame(-1) {
            Sheet { CatalogFilterContent(filter = richFilter, onChange = {}, onReset = {}, onApply = {}, scroll = false) }
        }
    }

    @Test
    fun catalogFilterSlider() = shoot("01f3_catalog_filter_years") {
        Frame(-1) {
            Sheet {
                CatalogFilterContent(
                    filter = CatalogFilter(yearFrom = 2024, yearTo = 2024, quarters = setOf("winter", "spring")),
                    onChange = {}, onReset = {}, onApply = {},
                )
            }
        }
    }

    /** «Одиночный фильм» and «Моя библиотека»: «Начатые» picked, «Просмотрено» excluded. */
    @Test
    @Config(qualifiers = "w400dp-h1600dp-xhdpi")
    fun catalogFilterLibrary() = shoot("01f4_catalog_filter_library") {
        val lists = listOf(
            app.hikari.data.db.CategoryEntity(id = 1, name = "Запланировано", status = "planned"),
            app.hikari.data.db.CategoryEntity(id = 2, name = "Смотрю", status = "watching"),
            app.hikari.data.db.CategoryEntity(id = 3, name = "Просмотрено", status = "completed"),
            app.hikari.data.db.CategoryEntity(id = 4, name = "Брошено", status = "dropped"),
            app.hikari.data.db.CategoryEntity(id = 7, name = "На вечер"),
        )
        Frame(-1) {
            Sheet {
                CatalogFilterContent(
                    filter = CatalogFilter(
                        standaloneMovie = true,
                        libraryIn = setOf(app.hikari.data.LibraryKeys.STARTED),
                        libraryOut = setOf(3L),
                    ),
                    onChange = {}, onReset = {}, onApply = {}, scroll = false, lists = lists,
                )
            }
        }
    }

    /** The episodes are there, their names are not yet: placeholders in their place, not names that change. */
    @Test
    fun detailsGuideLoading() = shoot("02l_details_guide_loading") {
        val episodes = Samples.episodes()
        Frame(-1, AppSettings(details = app.hikari.data.DetailsLook(order = app.hikari.data.DetailsOrder.EPISODES_FIRST))) {
            details(
                DetailsState(
                    loaded = true,
                    anime = Samples.anime(0),
                    episodes = episodes,
                    sourceName = "Kitsune · RU",
                    target = episodes[0],
                    guideReady = false,
                ),
            )
        }
    }

    @Composable
    private fun details(state: DetailsState) {
        DetailsContent(
            state = state,
            onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> },
            onPreviousSeen = {}, onMarkAll = {}, onSort = {}, onSeason = {}, onWebView = {},
            onShare = {}, onSearch = {}, onCoverBitmap = {},
        )
    }

    @Test
    fun details() = shoot("02_details") {
        val episodes = Samples.episodes()
        Frame(-1) {
            AccentOverride(Color(0xFFB24592)) {
                details(
                    DetailsState(
                        loaded = true,
                        anime = Samples.anime(0),
                        episodes = episodes,
                        sourceName = "Kitsune · RU",
                        target = episodes[4],
                        targetIsResume = true,
                        seenCount = 4,
                    ),
                )
            }
        }
    }

    /**
     * «Названия серий: По-русски»: whatever the source calls them, the episodes get their titles from AniLibria
     * (or «Серия N» where it has none), and the episodes with a frame have their number before the title.
     */
    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun detailsEpisodeNames() = shoot("02k_details_episode_names") {
        val episodes = Samples.episodes().mapIndexed { i, ep -> ep.copy(name = if (i % 2 == 0) "${i + 1} серия" else "Episode ${i + 1}") }
        val frames = (1..6).associateWith { "https://example.invalid/frame/$it.jpg" }
        val titles = mapOf(
            1 to "Конец приключений", 2 to "Дело-то вовсе не в магии!", 3 to "Магия для убийства",
            4 to "Пристанище душ", 5 to "Фантом", 7 to "Как в сказке",
        )
        Frame(-1, AppSettings(details = app.hikari.data.DetailsLook(order = app.hikari.data.DetailsOrder.EPISODES_FIRST))) {
            AccentOverride(Color(0xFFB24592)) {
                details(
                    DetailsState(
                        loaded = true,
                        anime = Samples.anime(0),
                        episodes = episodes,
                        sourceName = "Kitsune · RU",
                        target = episodes[4],
                        targetIsResume = true,
                        seenCount = 4,
                        frames = frames,
                        titles = titles,
                    ),
                )
            }
        }
    }

    /** A found source with its own episodes. */
    private fun option(entryId: Long, sourceId: Long, name: String, count: Int, watched: Boolean = false, isSora: Boolean = false, voice: String? = null): SourceOption {
        val base = Samples.episodes(animeId = entryId)
        val more = (13..count).map { n -> base.last().copy(id = n.toLong(), url = "/ep/$n", name = "Серия $n", episodeNumber = n.toFloat(), sourceOrder = 0) }
        val episodes = (base + more).take(count).map { ep ->
            val e = ep.copy(id = entryId * 100 + ep.id, scanlator = voice ?: ep.scanlator)
            if (watched) e else e.copy(seen = false, lastPositionMs = 0, durationMs = 0, lastWatchedAt = 0)
        }
        return SourceOption(entryId, sourceId, name, "ru", isSora = isSora, loading = false, episodes = episodes)
    }

    private val kitsune get() = option(1, 1, "Kitsune", 12, watched = true)
    private val tanuki get() = option(50, 2, "Tanuki", 9, voice = "AniLibria")
    private val soraDemo get() = option(60, 5, "Sora Demo", 13, isSora = true, voice = "Субтитры")
    private val searchDone = SourceSearch(started = true, running = false, done = 5, total = 5, found = 3)

    /** A Shikimori page with the sources found for it, as [DetailsViewModel] builds it. */
    private fun catalogState(options: List<SourceOption>, showAll: Boolean, search: SourceSearch = searchDone): DetailsState {
        val linked = Samples.anime(0, favorite = false)
        val own = options.first { it.entryId == linked.id }.episodes
        val merged = if (showAll) mergeEpisodes(options, linked.id) else emptyList()
        val (mergedTarget, mergedResume) = watchTarget(merged.map { it.episode }, 0.9f)
        val (target, resume) = watchTarget(own, 0.9f)
        return DetailsState(
            loaded = true,
            anime = Samples.catalogEntity(0),
            catalog = Samples.catalog(0),
            linked = linked,
            episodes = own,
            sourceName = "Kitsune",
            target = target,
            targetIsResume = resume,
            seenCount = if (showAll) merged.count { it.episode.seen } else own.count { it.seen },
            options = options,
            showAll = showAll,
            merged = merged,
            mergedTarget = merged.firstOrNull { it.episode == mergedTarget },
            mergedTargetIsResume = mergedResume,
            search = search,
        )
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun detailsCatalog() = shoot("02b_details_catalog") {
        Frame(-1) {
            AccentOverride(Color(0xFFB24592)) {
                details(catalogState(listOf(kitsune, tanuki, soraDemo), showAll = false))
            }
        }
    }

    /** The franchise of Frieren as «Связанные» shows it: the open season, a watched side story, the sequel started. */
    private fun sampleRelated(): List<RelatedTitle> {
        val s1 = Samples.catalog(0)
        fun other(id: Long, ru: String, kind: String, year: Int, n: Int, episodes: Int) =
            s1.copy(id = id, russian = ru, name = ru, kind = kind, year = year, poster = "https://img.example/poster/$n.jpg", episodes = episodes)
        return listOf(
            RelatedTitle(RelatedAnime(s1, aired = "2023-09-29", current = true), mark = "9 из 28"),
            RelatedTitle(RelatedAnime(other(56885, "Фрирен: Магия ●●", "ona", 2023, 3, 6), relation = "side_story", aired = "2023-10-11"), watched = true, mark = "Просмотрено"),
            RelatedTitle(RelatedAnime(other(59978, "Провожающая в последний путь Фрирен 2", "tv", 2026, 1, 12), relation = "sequel", aired = "2026-01-16"), mark = "Запланировано"),
            RelatedTitle(RelatedAnime(other(63816, "Фрирен: Золотая земля", "movie", 2027, 11, 1))),
        )
    }

    @Test
    @Config(qualifiers = "w400dp-h1100dp-xhdpi")
    fun detailsRelated() = shoot("02h_details_related") {
        Frame(-1) {
            AccentOverride(Color(0xFFB24592)) {
                DetailsContent(
                    state = catalogState(listOf(kitsune, tanuki, soraDemo), showAll = false),
                    onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> },
                    onPreviousSeen = {}, onMarkAll = {}, onSort = {}, onSeason = {}, onWebView = {},
                    onShare = {}, onSearch = {}, onCoverBitmap = {},
                    related = sampleRelated(),
                )
            }
        }
    }

    /** «Похожие» of Frieren: what the users of Shikimori recommend, one of them watched, one planned. */
    private fun sampleSimilar(): List<RelatedTitle> {
        val s1 = Samples.catalog(0)
        fun other(id: Long, ru: String, kind: String, year: Int, n: Int, episodes: Int, score: Double) =
            s1.copy(id = id, russian = ru, name = ru, kind = kind, year = year, poster = "https://img.example/poster/$n.jpg", episodes = episodes, score = score)
        return listOf(
            RelatedTitle(RelatedAnime(other(33352, "Вайолет Эвергарден", "tv", 2018, 4, 13, 8.69)), watched = true, mark = "Просмотрено"),
            RelatedTitle(RelatedAnime(other(41025, "Для тебя, Бессмертный", "tv", 2021, 5, 20, 8.35))),
            RelatedTitle(RelatedAnime(other(35851, "Укрась прощальное утро цветами обещания", "movie", 2018, 6, 1, 8.4)), mark = "Запланировано"),
            RelatedTitle(RelatedAnime(other(54492, "Монолог фармацевта", "tv", 2023, 7, 24, 8.84))),
        )
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun detailsSimilar() = shoot("02j_details_similar") {
        Frame(-1) {
            AccentOverride(Color(0xFFB24592)) {
                DetailsContent(
                    state = catalogState(listOf(kitsune, tanuki, soraDemo), showAll = false),
                    onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> },
                    onPreviousSeen = {}, onMarkAll = {}, onSort = {}, onSeason = {}, onWebView = {},
                    onShare = {}, onSearch = {}, onCoverBitmap = {},
                    related = sampleRelated(),
                    similar = sampleSimilar(),
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1100dp-xhdpi")
    fun detailsRelatedHome() = shoot("02i_details_related_home") {
        Frame(-1) {
            AccentOverride(Color(0xFFB24592)) {
                DetailsContent(
                    state = catalogState(listOf(kitsune, tanuki, soraDemo), showAll = false),
                    onBack = {}, onRefresh = {}, onFavorite = {}, onPlay = {}, onSeen = { _, _ -> },
                    onPreviousSeen = {}, onMarkAll = {}, onSort = {}, onSeason = {}, onWebView = {},
                    onShare = {}, onSearch = {}, onCoverBitmap = {},
                    related = sampleRelated(),
                    look = app.hikari.data.DetailsLook(relatedCards = app.hikari.data.RelatedCards.HOME),
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1300dp-xhdpi")
    fun settingsTorrents() = shoot("10t_settings_torrents") {
        Frame(-1) {
            Column(
                Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                app.hikari.ui.settings.TorrentSection(
                    settings = AppSettings(),
                    status = app.hikari.torrent.TorrServerManager.Status(running = true, base = "http://127.0.0.1:8090", version = "MatriX.136"),
                    onMode = {}, onServer = {}, onStopMinutes = {}, onEdit = {}, onCheck = {}, onWeb = {},
                )
                app.hikari.ui.settings.TorrentSection(
                    settings = AppSettings(torrentMode = app.hikari.data.TorrentMode.REMOTE, torrentAddress = "192.168.1.5:8090"),
                    status = app.hikari.torrent.TorrServerManager.Status(error = "Не отвечает"),
                    onMode = {}, onServer = {}, onStopMinutes = {}, onEdit = {}, onCheck = {}, onWeb = {},
                )
            }
        }
    }

    @Test
    fun updatesCalendar() = calendarShot("05c_updates_calendar", month = false)

    @Test
    @Config(qualifiers = "w400dp-h1000dp-xhdpi")
    fun updatesCalendarMonth() = calendarShot("05d_updates_calendar_month", month = true)

    private fun calendarShot(name: String, month: Boolean) = shoot(name) {
        // Tuesday, 10 November 2026, 12:00.
        val now = java.util.Calendar.getInstance().apply { set(2026, java.util.Calendar.NOVEMBER, 10, 12, 0, 0) }.timeInMillis
        fun at(days: Int, hour: Int, minute: Int = 0) = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            add(java.util.Calendar.DAY_OF_YEAR, days)
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
        }.timeInMillis
        fun rows(owner: Int, count: Int, every: Int, lastDaysAgo: Int, hour: Int, fetchOnly: Boolean = false): List<app.hikari.data.db.ReleaseRow> =
            (1..count).map { n ->
                val t = at(-lastDaysAgo - (count - n) * every, hour, 15)
                val e = EpisodeEntity(id = owner * 1000L + n, animeId = owner.toLong(), url = "/e/$n", name = "Серия $n", episodeNumber = n.toFloat(),
                    dateUpload = if (fetchOnly) 0 else t, dateFetch = if (fetchOnly) t else 0)
                app.hikari.data.db.ReleaseRow(e, entrySource = 1, entryStatus = 1, ownerId = owner.toLong(), ownerTitle = Samples.titles[owner],
                    ownerCover = "https://img.example/poster/$owner.jpg", ownerSource = 1)
            }
        val releases = rows(0, 9, 7, 0, 10) + rows(4, 15, 7, 1, 18) + rows(2, 3, 7, 9, 21) + rows(7, 6, 7, 6, 19, fetchOnly = true) + rows(3, 4, 7, 5, 17)
        Frame(-1) {
            UpdatesContent(
                days = emptyList(), sourceName = { "Kitsune" }, newSince = 0, lastCheck = now, intervalHours = 6, progress = null,
                showPermission = false, onAllowNotifications = {}, onRefresh = {}, onOpen = {}, onPlay = {}, onOpenFavorites = {},
                compact = true,
                calendarMode = app.hikari.ui.updates.CalendarMode.WEEK,
                onCalendar = {},
                calendarContent = {
                    app.hikari.ui.updates.ReleaseCalendarView(releases, month = month, sourceName = { "Kitsune" }, onOpen = {}, onPlay = {}, now = now)
                },
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun detailsAllSources() = shoot("02f_details_all_sources") {
        Frame(-1) {
            AccentOverride(Color(0xFFB24592)) {
                details(catalogState(listOf(kitsune, tanuki, soraDemo), showAll = true))
            }
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1100dp-xhdpi")
    fun detailsCatalogSearching() = shoot("02c_details_searching") {
        Frame(-1) {
            details(
                DetailsState(
                    loaded = true,
                    anime = Samples.catalogEntity(3, favorite = false).copy(linkedAnimeId = null),
                    catalog = Samples.catalog(3),
                    search = SourceSearch(started = true, running = true, done = 2, total = 5),
                ),
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1100dp-xhdpi")
    fun detailsCatalogNotFound() = shoot("02g_details_not_found") {
        Frame(-1) {
            details(
                DetailsState(
                    loaded = true,
                    anime = Samples.catalogEntity(3, favorite = false).copy(linkedAnimeId = null),
                    catalog = Samples.catalog(3),
                    search = SourceSearch(started = true, running = false, done = 5, total = 5, found = 0),
                ),
            )
        }
    }

    private fun autoFinder() = FinderState(
        started = true,
        sources = listOf(
            FoundSource(1, "Kitsune", "ru", loading = false, matches = listOf(Samples.sAnime(0))),
            FoundSource(5, "Sora Demo", "ru", isSora = true, loading = false, matches = listOf(Samples.sAnime(0))),
            FoundSource(2, "Tanuki", "ru", loading = false, matches = listOf(Samples.sAnime(0))),
            FoundSource(3, "Sakura", "en", loading = false),
            FoundSource(4, "Hikari Demo", "all", loading = false, error = "HTTP 503: сервер недоступен"),
        ),
    )

    @Test
    fun sourcePicker() = shoot("02d_source_picker") {
        Frame(-1) {
            Sheet {
                SourcePickerContent(
                    title = Samples.titles[0],
                    auto = autoFinder(),
                    manual = FinderState(),
                    options = listOf(kitsune, tanuki, soraDemo.copy(loading = true, episodes = emptyList())),
                    selected = 1,
                    showAll = false,
                    onSelect = {}, onShowAll = {}, onPick = { _, _ -> }, onRetry = {}, onManualSearch = {}, onOpenSources = {},
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1100dp-xhdpi")
    fun sourcePickerManual() = shoot("02e_source_picker_manual") {
        val manual = FinderState(
            started = true,
            manualQuery = "frieren",
            sources = listOf(
                FoundSource(1, "Kitsune", "ru", loading = false, matches = listOf(Samples.sAnime(0), Samples.sAnime(1))),
                FoundSource(2, "Tanuki", "ru", loading = false),
            ),
        )
        Frame(-1) {
            Sheet {
                SourcePickerContent(
                    title = Samples.titles[0],
                    auto = autoFinder().copy(sources = autoFinder().sources.map { it.copy(matches = emptyList()) }),
                    manual = manual,
                    options = emptyList(),
                    selected = null,
                    showAll = false,
                    onSelect = {}, onShowAll = {}, onPick = { _, _ -> }, onRetry = {}, onManualSearch = {}, onOpenSources = {},
                )
            }
        }
    }

    @Test
    fun episodeSources() = shoot("02h_episode_sources") {
        val merged = mergeEpisodes(listOf(kitsune, tanuki, soraDemo), 1L)
        val episode = merged[4]
        Frame(-1) {
            Sheet { EpisodeSourceContent(episode, episode.preferredVariant(1L), onPick = {}) }
        }
    }

    private val searchResults = listOf(
        SourceResult(1, "Kitsune", "ru", null, ResultState.Success((0..5).map(Samples::sAnime))),
        SourceResult(2, "Tanuki", "ru", null, ResultState.Success((3..8).map(Samples::sAnime))),
        SourceResult(3, "Sakura", "en", null, ResultState.Loading),
        SourceResult(4, "Hikari Demo", "all", null, ResultState.Error("HTTP 503: сервер недоступен")),
        SourceResult(5, "Sora Demo", "ru", null, ResultState.Success((4..6).map(Samples::sAnime)), isSora = true),
    )

    private fun searchTitles(): List<TitleResult> = (0..8).map { i ->
        val hits = searchResults.filter { r ->
            val items = (r.state as? ResultState.Success)?.items.orEmpty()
            items.any { it.title == Samples.sAnime(i).title }
        }.map { TitleHit(it, Samples.sAnime(i)) }
        TitleResult("t$i", Samples.sAnime(i).title, Samples.sAnime(i).thumbnail_url, hits.first().sourceId, hits)
    }.sortedByDescending { it.sourceCount }

    @Test
    fun searchCatalog() = shoot("03_search_catalog") {
        Frame(TAB_HOME) {
            SearchContent(
                state = SearchState(
                    query = "фрирен",
                    submitted = "фрирен",
                    catalog = CatalogSearch(query = "фрирен", items = Samples.catalogFeed().take(7), page = 1),
                    favoriteUrls = favoriteUrls,
                ),
                history = listOf("фрирен", "магическая битва"),
                onQueryChange = {}, onSearch = {}, onClearHistory = {}, onToggleOnlyResults = {},
                onOpen = { _, _ -> }, onOpenSource = { _, _ -> }, onOpenSources = {},
                onBack = {},
            )
        }
    }

    @Test
    fun search() = shoot("03b_search_sources") {
        Frame(TAB_HOME) {
            SearchContent(
                state = SearchState(query = "фрирен", submitted = "фрирен", results = searchResults, inSources = true, sourcesQuery = "фрирен"),
                titles = searchTitles(),
                grouped = true,
                history = listOf("фрирен", "магическая битва"),
                onQueryChange = {}, onSearch = {}, onClearHistory = {}, onToggleOnlyResults = {},
                onOpen = { _, _ -> }, onOpenSource = { _, _ -> }, onOpenSources = {},
                onBack = {},
            )
        }
    }

    @Test
    fun searchBySource() = shoot("03c_search_by_source") {
        Frame(-1) {
            SearchContent(
                state = SearchState(query = "фрирен", submitted = "фрирен", results = searchResults, inSources = true, sourcesQuery = "фрирен"),
                titles = searchTitles(),
                grouped = false,
                history = emptyList(),
                onQueryChange = {}, onSearch = {}, onClearHistory = {}, onToggleOnlyResults = {},
                onOpen = { _, _ -> }, onOpenSource = { _, _ -> }, onOpenSources = {},
                onBack = {},
            )
        }
    }

    @Test
    fun searchStart() = shoot("03d_search_start") {
        Frame(TAB_HOME) {
            SearchContent(
                state = SearchState(),
                history = listOf("фрирен", "магическая битва", "ван-пис"),
                onQueryChange = {}, onSearch = {}, onClearHistory = {}, onToggleOnlyResults = {},
                onOpen = { _, _ -> }, onOpenSource = { _, _ -> }, onOpenSources = {},
                onBack = {},
            )
        }
    }

    private fun source(id: Long, name: String, lang: String, pinned: Boolean = false) =
        SourceItem(id, name, lang, null, supportsLatest = true, pinned = pinned, configurable = id % 2 == 0L)

    private val browseSourcesState = SourcesState(
        pinned = listOf(source(1, "Kitsune", "ru", true), source(8, "AnimeGO", "ru", true).copy(isSora = true, repo = "Sora Modules")),
        sources = listOf(
            source(2, "Tanuki", "ru").copy(repo = "Demo repo", openedAt = 3),
            source(3, "Yuki", "ru").copy(repo = "Demo repo"),
            source(4, "Sakura", "en").copy(repo = "Demo repo", openedAt = 5),
            source(5, "Hoshi", "en").copy(repo = "Another repo"),
            source(9, "Kumo", "ja").copy(repo = "Another repo"),
            source(10, "Animes BR", "pt-BR").copy(repo = "Another repo"),
            source(6, "Hikari Demo", "all"),
            source(7, "Sora Demo", "all").copy(isSora = true, repo = "Sora Modules", openedAt = 9),
        ),
        loaded = true,
    )

    @Test
    @Config(qualifiers = "w400dp-h1250dp-xhdpi")
    fun browseSources() = shoot("04_sources") {
        Frame(-1) {
            BrowseContent(
                sources = browseSourcesState,
                options = BrowseOptions(collapsed = setOf(GroupKeys.sourceLang("ja"))),
                extensions = ExtensionsState(loaded = true),
                modules = ModulesState(loaded = true),
                tab = 0,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                onBack = {},
            )
        }
    }

    @Test
    fun browseSourcesByRepo() = shoot("04b_sources_by_repo") {
        Frame(-1) {
            BrowseContent(
                sources = browseSourcesState,
                options = BrowseOptions(sourcesSort = app.hikari.data.SourcesSort.REPO, collapsed = setOf(GroupKeys.sourceRepo("Another repo"))),
                extensions = ExtensionsState(loaded = true),
                modules = ModulesState(loaded = true),
                tab = 0,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                onBack = {},
            )
        }
    }

    @Test
    fun browseSourcesFiltered() = shoot("04c_sources_filtered") {
        Frame(-1) {
            BrowseContent(
                sources = browseSourcesState,
                options = BrowseOptions(sourcesSort = app.hikari.data.SourcesSort.RECENT, langFilter = "ru"),
                extensions = ExtensionsState(loaded = true),
                modules = ModulesState(loaded = true),
                tab = 0,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                onBack = {},
            )
        }
    }

    private fun available(name: String, lang: String, version: String = "14.3") = AvailableExtension(
        name = name,
        pkgName = "demo.ext.${name.lowercase()}",
        versionName = version,
        versionCode = 3,
        libVersion = 14.0,
        lang = lang,
        isNsfw = false,
        sources = listOf(AvailableSource(name.hashCode().toLong(), name, lang, "https://$name.example")),
        apkName = "$name.apk",
        iconUrl = "https://img.example/icon/$name.png",
        repoUrl = "https://repo.example",
        repoName = "Demo repo",
    )

    private fun module(id: Long, name: String, version: String, language: String, author: String, enabled: Boolean = true, updating: Boolean = false) =
        ModuleItem(id, name, version, app.hikari.sora.soraLanguageCode(language), language, author, null, "https://modules.example/$id.json", enabled, updating)

    @Test
    @Config(qualifiers = "w400dp-h1650dp-xhdpi")
    fun browseAddons() = shoot("05_addons") {
        val installed = InstalledExtension(
            name = "Kitsune", pkgName = "demo.ext.kitsune", versionName = "14.2", versionCode = 2, libVersion = 14.0,
            lang = "ru", isNsfw = false, sources = emptyList(), icon = null, isShared = false, signatureHash = "ab12",
            hasUpdate = true, iconUrl = "https://img.example/icon/kitsune.png",
        )
        Frame(-1) {
            BrowseContent(
                sources = SourcesState(loaded = true),
                extensions = ExtensionsState(
                    updates = listOf(installed),
                    installed = listOf(installed.copy(name = "Tanuki", pkgName = "demo.ext.tanuki", hasUpdate = false)),
                    available = listOf(
                        available("Yuki", "ru"), available("Kumo", "ru"), available("Sakura", "en"), available("Hoshi", "en"),
                        available("Animes", "pt-BR").copy(repoUrl = "https://other.example", repoName = "Other repo"),
                        available("Kaze", "ja").copy(repoUrl = "https://other.example", repoName = "Other repo"),
                    ),
                    newVersions = mapOf("demo.ext.kitsune" to "14.3"),
                    steps = mapOf("demo.ext.kumo" to InstallStep.Downloading(0.42f)),
                    hasRepos = true,
                    loaded = true,
                ),
                modules = ModulesState(
                    modules = listOf(
                        module(1, "Kumo Sora", "1.2.0", "Russian (DUB)", "demo").copy(updateVersion = "1.3.0"),
                        module(2, "Ame", "0.9", "Russian (SUB)", "someone", updating = true),
                        module(3, "Sakura Sora", "2.0.1", "English", "", enabled = false),
                    ),
                    loaded = true,
                ),
                tab = 1,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                libraryUrl = "https://modules.example/library",
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1100dp-xhdpi")
    fun browseSoraRepo() = shoot("05c_addons_sora_repo") {
        fun entry(name: String, category: String, language: String, version: String, author: String) =
            RepoModuleItem(
                SoraRepoEntry(name, "https://sora-modules.example/$name.json", category = category, language = language, version = version, author = author),
                adding = name == "Hianime",
            )
        Frame(-1) {
            BrowseContent(
                sources = SourcesState(loaded = true),
                extensions = ExtensionsState(loaded = true, hasRepos = true),
                modules = ModulesState(
                    modules = listOf(module(1, "AnimeGO", "1.4.2", "Russian", "demo")),
                    repos = listOf(
                        ModuleRepoSection(
                            url = "https://sora-modules.xdfke.me/modules/?embed=true",
                            name = "Sora Modules",
                            modules = listOf(
                                entry("AnimeKai", "anime", "English (SUB/DUB)", "1.0.7", "50/50"),
                                entry("Hianime", "anime", "English", "2.1.0", "xdfke"),
                                entry("Animelib", "anime", "Russian", "0.4.1", "cufiy"),
                                entry("FlixHQ", "movies", "English", "1.3", "Hamzo"),
                                entry("Tubi", "shows", "English", "1.0", ""),
                                entry("Pluto TV", "live", "Multi", "0.9", "50/50"),
                            ),
                            hidden = 41,
                        ),
                    ),
                    loaded = true,
                ),
                tab = 1,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1000dp-xhdpi")
    fun browseAddonsByLanguage() = shoot("05d_addons_by_language") {
        Frame(-1) {
            BrowseContent(
                sources = SourcesState(loaded = true),
                options = BrowseOptions(addonsSort = app.hikari.data.AddonsSort.LANGUAGE, collapsed = setOf(GroupKeys.INSTALLED, GroupKeys.addonLang("en"))),
                extensions = ExtensionsState(
                    installed = listOf(
                        InstalledExtension(
                            name = "Tanuki", pkgName = "demo.ext.tanuki", versionName = "14.2", versionCode = 2, libVersion = 14.0,
                            lang = "ru", isNsfw = false, sources = emptyList(), icon = null, isShared = false, signatureHash = "ab12",
                        ),
                    ),
                    available = listOf(available("Yuki", "ru"), available("Sakura", "en"), available("Hoshi", "en"), available("Kaze", "ja")),
                    hasRepos = true,
                    loaded = true,
                ),
                modules = ModulesState(
                    modules = listOf(module(1, "AnimeGO", "1.4.2", "Russian", "demo")),
                    repos = listOf(
                        ModuleRepoSection(
                            url = "https://sora-modules.example/",
                            name = "Sora Modules",
                            modules = listOf(
                                RepoModuleItem(SoraRepoEntry("Animelib", "https://sora-modules.example/animelib.json", category = "anime", language = "Russian", version = "0.4.1"), false),
                                RepoModuleItem(SoraRepoEntry("Hianime", "https://sora-modules.example/hianime.json", category = "anime", language = "English", version = "2.1.0"), false),
                            ),
                            hidden = 0,
                        ),
                    ),
                    loaded = true,
                ),
                tab = 1,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
            )
        }
    }

    @Test
    fun addonDetails() = shoot("05e_addon_details") {
        Frame(-1) {
            app.hikari.ui.browse.AddonDetailsContent(
                name = "Kumo Sora",
                kind = "Sora",
                version = "v1.2.0",
                language = "Русский",
                onBack = {},
                onRemove = {},
                icon = { app.hikari.ui.components.DrawableIcon(null, size = 56.dp) },
                description = "Автор: demo",
                enabled = true,
                onToggle = {},
                onCopyLink = {},
                update = app.hikari.ui.browse.AddonUpdate("Обновить до v1.3.0", {}, available = true),
                sources = listOf(app.hikari.ui.browse.AddonSourceAction(1L, "Kumo Sora", "Русский", onOpen = {})),
            )
        }
    }

    @Test
    fun soraSourceCatalog() = shoot("12_sora_source_popular") {
        Frame(-1) {
            app.hikari.ui.source.SourceContent(
                state = app.hikari.ui.source.SourceState(
                    sourceId = 7, name = "AnimeGO", lang = "ru", supportsLatest = true, fromCatalog = true,
                    listing = app.hikari.ui.source.Listing.POPULAR, items = (0..4).map(Samples::sAnime),
                    page = 1, loading = true, checking = 11 to 18,
                ),
                inLibrary = emptySet(),
                onBack = {}, onQuery = {}, onSearch = {}, onListing = {}, onFilters = {}, onLoadMore = {}, onRetry = {},
                onOpen = {}, onWebView = {}, onPrefs = {},
            )
        }
    }

    @Test
    fun browseAddonsEmpty() = shoot("05b_addons_empty") {
        Frame(-1) {
            BrowseContent(
                sources = SourcesState(loaded = true),
                extensions = ExtensionsState(loaded = true),
                modules = ModulesState(loaded = true),
                tab = 1,
                onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                onBack = {},
            )
        }
    }

    @Test
    fun favorites() = shoot("10_favorites") {
        val items = Samples.library().mapIndexed { i, item ->
            if (i % 2 == 0) item.copy(anime = Samples.catalogEntity(i)) else item
        }
        Frame(TAB_FAVORITES) {
            FavoritesContent(
                state = FavoritesState(loading = false, items = items, total = items.size, sort = LibrarySort.RECENT, filter = LibraryFilter.ALL),
                onOpenAnime = {}, onOpenHome = {}, onUpdate = {}, onFilter = {}, onSort = {},
            )
        }
    }

    @Test
    fun favoritesEmpty() = shoot("10b_favorites_empty") {
        Frame(TAB_FAVORITES) {
            FavoritesContent(
                state = FavoritesState(loading = false),
                onOpenAnime = {}, onOpenHome = {}, onUpdate = {}, onFilter = {}, onSort = {},
            )
        }
    }

    @Test
    fun favoritesSearch() = shoot("10c_favorites_search") {
        val items = Samples.library().take(2)
        Frame(TAB_FAVORITES) {
            FavoritesContent(
                state = FavoritesState(loading = false, items = items, total = 12, query = "но"),
                onOpenAnime = {}, onOpenHome = {}, onUpdate = {}, onFilter = {}, onSort = {},
            )
        }
    }

    private fun historyTitle(i: Int, number: Int, name: String, seen: Int, total: Int, agoMin: Long, sources: List<Long>, progress: Float = 0f, done: Boolean = false, favorite: Boolean = false): HistoryTitle {
        val at = System.currentTimeMillis() - agoMin * 60_000
        return HistoryTitle(
            ownerId = i + 1L,
            title = Samples.titles[i],
            cover = "https://img.example/poster/$i.jpg",
            coverSource = 1,
            last = EpisodeEntity(
                id = 1000L + i, animeId = i + 1L, url = "/e/$i", name = name, episodeNumber = number.toFloat(),
                seen = done, lastPositionMs = (progress * 24 * 60_000).toLong(), durationMs = 24 * 60_000L, lastWatchedAt = at,
            ),
            lastSource = sources.first(), watchedAt = at, seen = seen, total = total, sources = sources, entryIds = listOf(i + 1L),
            favorite = favorite,
        )
    }

    private val historyItems by lazy {
        listOf(
            historyTitle(0, 7, "Серия 7", seen = 6, total = 28, agoMin = 12, sources = listOf(1, 2), progress = 0.42f, favorite = true),
            historyTitle(3, 4, "Призраки умерших", seen = 4, total = 12, agoMin = 95, sources = listOf(2), done = true),
            historyTitle(1, 9, "Episode 09", seen = 8, total = 12, agoMin = 60 * 26, sources = listOf(1), progress = 0.74f),
            historyTitle(4, 24, "Серия 24", seen = 24, total = 24, agoMin = 60 * 27, sources = listOf(3, 1, 2), done = true, favorite = true),
            historyTitle(2, 1, "Серия 1", seen = 0, total = 24, agoMin = 60 * 24 * 5, sources = listOf(3), progress = 0.1f),
        )
    }

    private val sourceNames = mapOf(1L to "Kitsune", 2L to "AnimeGO", 3L to "Tanuki")

    @Test
    fun history() = shoot("11_history") {
        Frame(TAB_HISTORY) {
            HistoryContent(historyItems, sourceName = { sourceNames[it] }, onContinue = {}, onOpenAnime = {}, onRemove = {}, onClearAll = {})
        }
    }

    private fun updateRow(i: Int, number: Int, agoMin: Long, seen: Boolean = false, source: Long = 1): UpdateRow {
        val at = System.currentTimeMillis() - agoMin * 60_000
        return UpdateRow(
            EpisodeEntity(
                id = 5000L + i * 100 + number, animeId = 100L + i, url = "/u/$i/$number", name = "Серия $number",
                episodeNumber = number.toFloat(), seen = seen, dateFetch = at,
            ),
            entrySource = source, ownerId = i + 1L, ownerTitle = Samples.titles[i], ownerCover = "https://img.example/poster/$i.jpg", ownerSource = 1,
        )
    }

    @Test
    fun activityBarButtons() = shoot("11e_activity_bar") {
        val now = System.currentTimeMillis()
        val slot = remember { app.hikari.ui.components.HeaderSlot() }
        Frame(TAB_UPDATES) {
            Column(Modifier.fillMaxSize()) {
                app.hikari.ui.components.PagesHeader(titles = listOf("Новое", "История"), selected = 0, onSelect = {}) {
                    slot.actions?.invoke(this)
                }
                UpdatesContent(
                    days = previewDays(updateRows, now), sourceName = { sourceNames[it] }, newSince = now - 60 * 60_000,
                    lastCheck = now - 20 * 60_000, intervalHours = 12, progress = null, showPermission = false,
                    onAllowNotifications = {}, onRefresh = {}, onOpen = {}, onPlay = {}, onOpenFavorites = {},
                    compact = true, headerSlot = slot,
                    filters = listOf(app.hikari.ui.components.SheetChoice("Показывать", listOf("Все серии", "Только непросмотренные"), 1, {})),
                )
            }
        }
    }

    private val updateRows by lazy {
        listOf(
            updateRow(0, 12, agoMin = 20), updateRow(0, 13, agoMin = 20),
            updateRow(3, 5, agoMin = 140, source = 2),
            updateRow(1, 10, agoMin = 60 * 25, seen = true),
            updateRow(4, 1, agoMin = 60 * 26, source = 3), updateRow(4, 2, agoMin = 60 * 26, source = 3), updateRow(4, 3, agoMin = 60 * 26, source = 3),
            updateRow(2, 8, agoMin = 60 * 24 * 4),
        )
    }

    @Test
    fun updates() = shoot("11b_updates") {
        val now = System.currentTimeMillis()
        Frame(TAB_UPDATES) {
            UpdatesContent(
                days = previewDays(updateRows, now), sourceName = { sourceNames[it] }, newSince = now - 60 * 60_000,
                lastCheck = now - 20 * 60_000, intervalHours = 12, progress = null, showPermission = false,
                onAllowNotifications = {}, onRefresh = {}, onOpen = {}, onPlay = {}, onOpenFavorites = {},
            )
        }
    }

    @Test
    fun updatesEmpty() = shoot("11c_updates_empty") {
        Frame(TAB_UPDATES) {
            UpdatesContent(
                days = emptyList(), sourceName = { null }, newSince = 0, lastCheck = 0, intervalHours = 12, progress = null,
                showPermission = true, onAllowNotifications = {}, onRefresh = {}, onOpen = {}, onPlay = {}, onOpenFavorites = {},
            )
        }
    }

    @Test
    fun updatesChecking() = shoot("11d_updates_checking") {
        val now = System.currentTimeMillis()
        Frame(TAB_UPDATES, AppSettings(themeMode = app.hikari.data.ThemeMode.LIGHT)) {
            UpdatesContent(
                days = previewDays(updateRows.take(3), now), sourceName = { sourceNames[it] }, newSince = 0,
                lastCheck = now - 26 * 3600_000L, intervalHours = 6, progress = 0.4f, showPermission = false,
                onAllowNotifications = {}, onRefresh = {}, onOpen = {}, onPlay = {}, onOpenFavorites = {},
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun tabsEditor() = shoot("13_tabs_editor") {
        Frame(-1) { TabsEditorContent(AppSettings(), null, onBack = {}) }
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun tabsEditorFull() = shoot("13b_tabs_editor_full") {
        val s = AppSettings(
            tabs = listOf(AppTab.HOME, AppTab.SEARCH, AppTab.SOURCES, AppTab.HISTORY, AppTab.SETTINGS),
            startTab = AppTab.SEARCH,
            navLabels = NavLabels.SELECTED,
        )
        Frame(-1, s) { TabsEditorContent(s, null, onBack = {}) }
    }

    @Composable
    private fun Caption(text: String) =
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp))

    @Test
    fun navBars() = shoot("13c_nav_bars") {
        Frame(-1) {
            val five = tabs(listOf(AppTab.HOME, AppTab.SEARCH, AppTab.FAVORITES, AppTab.HISTORY, AppTab.SETTINGS))
            val three = tabs(listOf(AppTab.HOME, AppTab.HISTORY, AppTab.SETTINGS))
            Column(Modifier.fillMaxSize().padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Caption("Плавающая · всегда")
                BottomNavBar(tabs(), 0, null, insets = false) {}
                Caption("Плавающая · у выбранной (5 вкладок)")
                BottomNavBar(five, 2, null, labels = NavLabels.SELECTED, insets = false) {}
                Caption("Плавающая · без подписей (3 вкладки)")
                BottomNavBar(three, 1, null, labels = NavLabels.NEVER, insets = false) {}
                Caption("Плавающая · 5 вкладок")
                BottomNavBar(five, 4, null, insets = false) {}
                Caption("Во всю ширину · всегда")
                BottomNavBar(tabs(), 1, null, style = NavBarStyle.FULL, insets = false) {}
                Caption("Во всю ширину · у выбранной")
                BottomNavBar(five, 3, null, style = NavBarStyle.FULL, labels = NavLabels.SELECTED, insets = false) {}
            }
        }
    }

    @Test
    fun homeFullBar() = shoot("01g_home_full_bar") {
        Frame(TAB_HOME, AppSettings(navStyle = NavBarStyle.FULL)) { home(homeState) }
    }

    @Test
    fun homeLightFiveTabs() = shoot("01h_home_light_five_tabs") {
        val s = AppSettings(
            themeMode = app.hikari.data.ThemeMode.LIGHT,
            tabs = listOf(AppTab.HOME, AppTab.SEARCH, AppTab.FAVORITES, AppTab.HISTORY, AppTab.SETTINGS),
            navLabels = NavLabels.SELECTED,
        )
        Frame(TAB_HOME, s) { home(homeState) }
    }

    private val settingsLangs = listOf("all", "ru", "en", "ja")

    @Test
    @Config(qualifiers = "w400dp-h3000dp-xhdpi")
    fun settings() = shoot("06_settings") {
        Frame(TAB_SETTINGS) {
            SettingsContent(
                AppSettings(moduleLibraryUrl = "https://modules.example/library"), null, settingsLangs,
                {}, {}, {}, {}, {}, {},
                sourcesSummary = "3 расширения · 2 модуля",
            )
        }
    }

    @Test
    fun settingsLight() = shoot("06b_settings_light") {
        Frame(TAB_SETTINGS, AppSettings(themeMode = app.hikari.data.ThemeMode.LIGHT)) {
            SettingsContent(AppSettings(themeMode = app.hikari.data.ThemeMode.LIGHT), null, settingsLangs, {}, {}, {}, {}, {}, {})
        }
    }

    /** Scrolled «Мои источники»: the rows melt away under the switch instead of being cut at its edge. */
    @Test
    fun homeSourcesScrolled() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Frame(TAB_HOME) {
                Column(Modifier.fillMaxSize()) {
                    HomeTopBar(page = HomePage.SOURCES, onPage = {}, onSearch = {})
                    Box(Modifier.weight(1f)) {
                        BrowseContent(
                            sources = SourcesState(
                                pinned = listOf(source(1, "Kitsune", "ru", true)),
                                sources = listOf(
                                    source(2, "Tanuki", "ru"), source(3, "Yuki", "ru"), source(4, "Ookami", "ru"), source(5, "Kumo", "ru"),
                                    source(6, "Hikari Demo", "all"), source(7, "Sora Demo", "all").copy(isSora = true),
                                    source(8, "Hoshi", "all"), source(9, "Tsuki", "all"),
                                ),
                                loaded = true,
                            ),
                            extensions = ExtensionsState(loaded = true),
                            modules = ModulesState(loaded = true),
                            tab = 0,
                            onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                            onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                            onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                            embedded = true,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Tanuki").performTouchInput { swipeUp(startY = centerY, endY = centerY - 330f, durationMillis = 600) }
        compose.mainClock.advanceTimeBy(1_200)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/06d_home_sources_scrolled.png")
    }

    @Test
    fun homeSources() = shoot("06c_home_sources") {
        Frame(TAB_HOME) {
            Column(Modifier.fillMaxSize()) {
                HomeTopBar(page = HomePage.SOURCES, onPage = {}, onSearch = {})
                Box(Modifier.weight(1f)) {
                    BrowseContent(
                        sources = SourcesState(
                            pinned = listOf(source(1, "Kitsune", "ru", true)),
                            sources = listOf(
                                source(2, "Tanuki", "ru"), source(3, "Yuki", "ru"),
                                source(6, "Hikari Demo", "all"), source(7, "Sora Demo", "all").copy(isSora = true),
                            ),
                            loaded = true,
                        ),
                        extensions = ExtensionsState(loaded = true),
                        modules = ModulesState(loaded = true),
                        tab = 0,
                        onTab = {}, onOpenSource = { _, _ -> }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                        onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                        onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                        embedded = true,
                    )
                }
            }
        }
    }

    private object NoActions : PlayerActions {
        override fun back() = Unit
        override fun next() = Unit
        override fun prev() = Unit
        override fun playEpisode(id: Long) = Unit
        override fun selectVideo(hoster: Int, video: Int) = Unit
        override fun loadHoster(hoster: Int) = Unit
        override fun loadAllHosters() = Unit
        override fun retry() = Unit
        override fun openWebView(url: String) = Unit
        override fun enterPip() = Unit
        override val pipSupported = true
        override fun setSubtitleScale(scale: Float) = Unit
        override var brightness: Float = -1f
    }

    private fun playerState(): PlayerState {
        val episodes = Samples.episodes()
        val video = Video(
            videoUrl = "https://video.example/1080.m3u8",
            videoTitle = "1080p",
            resolution = 1080,
            subtitleTracks = listOf(Track("https://video.example/ru.vtt", "Русский"), Track("https://video.example/en.vtt", "English")),
            timestamps = listOf(TimeStamp(60.0, 150.0, "Opening", ChapterType.Opening), TimeStamp(1290.0, 1380.0, "Ending", ChapterType.Ending)),
        )
        return PlayerState(
            animeId = 1,
            animeTitle = Samples.titles[0],
            sourceId = 1,
            episode = episodes[4],
            episodeTitle = "Серия 5 · Призраки умерших",
            playlist = episodes,
            hasPrev = true,
            hasNext = true,
            hosters = listOf(
                HosterItem("Сервер 1", listOf(video, video.copy(videoTitle = "720p", resolution = 720), video.copy(videoTitle = "480p", resolution = 480))),
                HosterItem("Сервер 2", loading = true),
                HosterItem("Резервный", error = "Таймаут"),
            ),
            status = null,
            playback = Playback(1, 5, video, emptyMap(), 0, 0, 0),
        )
    }

    @Composable
    private fun FakeVideo() {
        val frame = remember { FakeArt.scene("frieren-episode-scene-wide", 1280, 720).asImageBitmap() }
        Image(frame, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun player() = shoot("07_player", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    /** A source with several dubs in one list: «Качество» and «Озвучка» instead of one «Видео». */
    private fun multiDubState(pick: QualityPick = QualityPick.Auto, byDub: Boolean = false): PlayerState {
        val base = playerState()
        fun v(title: String, res: Int) = Video(videoUrl = "https://video.example/${title.hashCode()}.m3u8", videoTitle = title, resolution = res)
        val videos = listOf(
            v("AniLibria 1080p", 1080), v("AniLibria 720p", 720),
            v("AniDUB 720p", 720), v("AniDUB 480p", 480),
            v("Studio Band 1080p", 1080), v("Studio Band 720p", 720), v("Studio Band 480p", 480),
            v("JAM CLUB 720p", 720),
        )
        return base.copy(
            hosters = listOf(HosterItem("Видео", videos), HosterItem("Резервный", loading = true)),
            playback = Playback(1, 5, videos[0], emptyMap(), 0, 0, 0),
            qualityPick = pick,
            byDub = byDub,
        )
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerSkipManual() = shoot("07b_player_skip", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                // 1:15 — inside the opening (1:00–2:30); skipping by hand.
                player = remember { FakePlayer(24 * 60_000L, 75_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerSkipCountdown() = shoot("07c_player_skip_auto", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 75_000) },
                settings = AppSettings(autoSkipOpening = true, controlsHideMs = 0),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerEndingToNext() = shoot("07f_player_ending", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                // 21:40 — inside the ending (21:30–23:00) with a next episode: the same corner as the opening.
                player = remember { FakePlayer(24 * 60_000L, 21 * 60_000L + 40_000) },
                settings = AppSettings(autoSkipEnding = true, controlsHideMs = 0),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerSkipped() = shoot("07d_player_skipped", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            Box(Modifier.fillMaxSize()) {
                FakeVideo()
                app.hikari.ui.player.SkipCornerView(
                    corner = app.hikari.ui.player.SkipCorner.Skipped(TimeStamp(60.0, 148.0, "Opening", ChapterType.Opening)),
                    controlsVisible = false,
                    playing = true,
                    onSkip = { _, _ -> }, onCancel = {}, onUndo = {}, onNext = {}, onDismissEnded = {},
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerTorrents() = shoot("07e_player_torrents", settle = 400) {
        fun mag(n: Int) = "magnet:?xt=urn:btih:${n.toString().padStart(40, '0')}"
        val videos = listOf(
            // Torrentio: the quality, the torrent, the peers, the size and the site on lines of their own; the hash for «dn».
            Video(
                videoUrl = "${mag(1)}&dn=${"1".padStart(40, '0')}&index=0",
                videoTitle = "1080p HDR\n[Beatrice-Raws] Kimi no Na wa / Your Name [BDRip 1920x1080 HEVC HDR DTSHD]\n👤 56 💾 2.1 GB ⚙️ NyaaSi",
            ),
            Video(videoUrl = mag(2), videoTitle = "[AniLibria.TV] Провожающая в последний путь Фрирен - 05 [WEBRip 1080p HEVC]"),
            Video(videoUrl = mag(3), videoTitle = "[Erai-raws] Sousou no Frieren - 05 [720p]"),
        )
        val meta = mapOf(
            videos[0].videoUrl to app.hikari.torrent.TorrentMeta.parse(videos[0].videoTitle, videos[0].videoUrl),
            mag(2) to app.hikari.torrent.TorrentMeta(name = videos[1].videoTitle, site = "AniLibria", group = "AniLibria", sizeBytes = 780_000_000, seeders = 12, leechers = 3, tags = listOf("1080p", "HEVC", "WEB"), files = 3, peersChecked = true),
            mag(3) to app.hikari.torrent.TorrentMeta(name = videos[2].videoTitle, site = "Nyaa", group = "Erai-raws", sizeBytes = 650_000_000, seeders = 2, tags = listOf("720p"), peersChecked = true),
        )
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState().copy(
                    hosters = listOf(HosterItem("Nyaa", videos)),
                    playback = Playback(1, 5, videos[1], emptyMap(), 0, 0, 1),
                    torrentMeta = meta,
                ),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Quality,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerTorrentDubs() = shoot("07f_player_torrent_dubs", settle = 400) {
        // A RUS(ext) release: the dubs of the episode are files of their own, loaded when chosen.
        fun track(path: String, label: String) = Track("http://127.0.0.1:8090/stream/$path?link=h&index=1&play", label)
        val chosen = track("ep05.AniLibria.mka", "RUS Sound · AniLibria")
        val stream = Video(videoUrl = "http://127.0.0.1:8090/stream/ep05.mkv?link=h&index=9&play", videoTitle = "1080p", audioTracks = listOf(chosen))
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState().copy(
                    playback = Playback(1, 5, stream, emptyMap(), 0, 0, 0, selectAudioUrl = chosen.url),
                    externalAudio = listOf(chosen, track("ep05.Студийная Банда.mka", "RUS Sound · Студийная Банда"), track("ep05.JAM.mka", "RUS Sound · JAM Club")),
                ),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Audio,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerDubs() = shoot("08k_player_dubs", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = multiDubState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerDubQuality() = shoot("08l_player_dub_quality", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = multiDubState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.QualityPick,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerDubQualitiesOfDub() = shoot("08n_player_dub_qualities", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = multiDubState(byDub = true),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.QualityPick,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerDubList() = shoot("08m_player_dub_list", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = multiDubState(QualityPick.Height(1080)),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Dub,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerQuality() = shoot("08_player_quality", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Quality,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerSettings() = shoot("08b_player_settings", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Settings,
            )
        }
    }

    @Test
    @Config(qualifiers = "w1000dp-h900dp-land-xhdpi")
    fun playerSettingsTall() = shoot("08c_player_settings_full", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(holdSpeed = 3f, gestureVolume = false, swapLevelSides = true),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Settings,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerError() = shoot("09_player_error", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState().copy(error = "Сервер ответил ошибкой 403. Попробуйте другое видео.", webUrl = "https://example.org/ep/5"),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000, playing = false) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerLayoutEditor() = shoot("08d_player_layout", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.Layout,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerLayoutEditorSelected() = shoot("08e_player_layout_move", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            app.hikari.ui.player.PlayerLayoutEditor(
                settings = AppSettings(),
                actions = NoActions,
                onBack = {},
                onClose = {},
                initialSelected = app.hikari.data.PlayerControl.Speed,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerLayoutEditorSeekStep() = shoot("08l_player_layout_seek_step", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            app.hikari.ui.player.PlayerLayoutEditor(
                settings = AppSettings(seekStepSec = 7, skipStepSec = 93),
                actions = NoActions,
                onBack = {},
                onClose = {},
                initialSelected = app.hikari.data.PlayerControl.Rewind,
            )
        }
    }

    /** The double-tap hint fades out where it was and with what it said, instead of jumping to the left with «+0 с». */
    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun doubleTapHintFadesInPlace() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(AppSettings(amoled = true)) {
                PlayerScreen(
                    state = playerState(),
                    player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                    settings = AppSettings(),
                    inPip = false,
                    actions = NoActions,
                    surface = { FakeVideo() },
                )
            }
        }
        compose.mainClock.advanceTimeBy(400)
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { doubleClick(androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.35f)) }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("+10 с").assertExists()
        // The hint stays for 750 ms, then fades out for 350 ms: look in the middle of the fade.
        compose.mainClock.advanceTimeBy(700)
        val fading = compose.onNodeWithText("+10 с").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("the hint moved while fading: $fading", fading.center.x > root.center.x)
        compose.onNodeWithText("+0 с").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(1000)
        compose.onNodeWithText("+10 с").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerOddSeekStep() = shoot("07b_player_seek_step", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(seekStepSec = 15),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerLayoutEditorDrag() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HikariTheme(AppSettings(amoled = true)) {
                app.hikari.ui.player.PlayerLayoutEditor(settings = AppSettings(), actions = NoActions, onBack = {}, onClose = {})
            }
        }
        compose.mainClock.advanceTimeBy(400)
        compose.mainClock.autoAdvance = true
        // The button under the finger has the same name: the first one is the button on the player.
        val item = compose.onAllNodesWithContentDescription("Субтитры").onFirst()
        val from = item.fetchSemanticsNode().boundsInRoot
        item.performTouchInput {
            down(center)
            repeat(6) { moveBy(androidx.compose.ui.geometry.Offset(0f, 12f)) }
        }
        compose.mainClock.advanceTimeBy(300)
        val target = compose.onNodeWithText("Скрыть").fetchSemanticsNode().boundsInRoot
        item.performTouchInput {
            val to = target.center - from.topLeft
            val steps = 8
            val start = center + androidx.compose.ui.geometry.Offset(0f, 72f)
            repeat(steps) { i -> moveTo(start + (to - start) * ((i + 1) / steps.toFloat())) }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(400)
        compose.onRoot().captureRoboImage("$OUT/08h_player_layout_drag.png")

        // Let go over «Скрыть»: the button leaves the player and is counted as hidden, not in «Ещё».
        item.performTouchInput { up() }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Субтитры").assertCountEquals(0)
        compose.onNodeWithContentDescription("Скрыто: 1").assertExists()
        compose.onNodeWithContentDescription("Ещё: 4").assertExists()
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerLayoutEditorHidden() = shoot("08j_player_layout_hidden", settle = 400) {
        val layout = app.hikari.data.PlayerLayout.Default
            .remove(app.hikari.data.PlayerControl.Pip)
            .remove(app.hikari.data.PlayerControl.Lock)
            .remove(app.hikari.data.PlayerControl.Rotate)
        HikariTheme(AppSettings(amoled = true)) {
            app.hikari.ui.player.PlayerLayoutEditor(
                settings = AppSettings(playerLayout = layout),
                actions = NoActions,
                onBack = {},
                onClose = {},
                initialPick = app.hikari.ui.player.EditorPick.OFF,
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h860dp-xhdpi")
    fun playerLayoutEditorPortrait() = shoot("08k_player_layout_portrait", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            app.hikari.ui.player.PlayerLayoutEditor(settings = AppSettings(), actions = NoActions, onBack = null, onClose = {})
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerMorePanel() = shoot("08i_player_more", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initialPanel = PlayerPanel.More,
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerCustomLayout() = shoot("08f_player_custom", settle = 400) {
        val layout = app.hikari.data.PlayerLayout(
            mapOf(
                app.hikari.data.PlayerZone.Top to listOf(
                    app.hikari.data.PlayerControl.Lock,
                    app.hikari.data.PlayerControl.Subtitles,
                    app.hikari.data.PlayerControl.Mute,
                    app.hikari.data.PlayerControl.Settings,
                ),
                app.hikari.data.PlayerZone.Center to listOf(app.hikari.data.PlayerControl.PlayPause),
                app.hikari.data.PlayerZone.BottomStart to listOf(app.hikari.data.PlayerControl.Time, app.hikari.data.PlayerControl.Speed),
                app.hikari.data.PlayerZone.BottomEnd to listOf(app.hikari.data.PlayerControl.Skip, app.hikari.data.PlayerControl.Episodes),
            ),
        )
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(playerLayout = layout, showTitle = false, showRemaining = true, controlsScale = 1.15f),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun playerLocked() = shoot("08g_player_locked", settle = 400) {
        HikariTheme(AppSettings(amoled = true)) {
            PlayerScreen(
                state = playerState(),
                player = remember { FakePlayer(24 * 60_000L, 7 * 60_000L + 42_000) },
                settings = AppSettings(),
                inPip = false,
                actions = NoActions,
                surface = { FakeVideo() },
                initiallyLocked = true,
            )
        }
    }

    @Test
    fun reposAndModules() = shoot("11_repos_modules") {
        Frame(-1) {
            app.hikari.ui.browse.ReposContent(
                repos = listOf(
                    app.hikari.data.db.RepoEntity(baseUrl = "https://raw.githubusercontent.com/demo/extensions/repo", name = "Demo Extensions", fingerprint = "ab12"),
                ),
                errors = emptyMap(),
                input = "https://example.org/broken.json",
                adding = false,
                onInput = {}, onPaste = {}, onAdd = {}, onDelete = {}, onBack = {},
                modules = listOf(
                    app.hikari.sora.SoraModule(
                        "https://example.org/modules/animego.json",
                        app.hikari.sora.SoraManifest(sourceName = "AnimeGO", version = "1.4.2", language = "Russian", scriptUrl = "animego.js"),
                    ),
                ),
                moduleRepos = listOf(
                    app.hikari.sora.SoraRepo(
                        url = "https://sora-modules.xdfke.me/modules/?embed=true",
                        indexUrl = "https://sora-modules.xdfke.me/modules.json",
                        name = "Sora Modules",
                        modules = List(175) { app.hikari.sora.SoraRepoEntry("M$it", "https://m.example/$it.json") },
                    ),
                ),
                results = listOf(
                    app.hikari.ui.browse.LinkResult("sora://default_page?url=https%3A%2F%2Fsora-modules.xdfke.me%2Fmodules%2F%3Fembed%3Dtrue", true, "Каталог модулей «Sora Modules» — 175 модулей, они в «Источники → Расширения»"),
                    app.hikari.ui.browse.LinkResult("sora://module?url=https://example.org/modules/animego.json", true, "Модуль Sora «AnimeGO»"),
                    app.hikari.ui.browse.LinkResult("https://example.org/broken.json", false, "Не похоже ни на репозиторий, ни на модуль Sora: HTTP 404"),
                ),
            )
        }
    }
}
