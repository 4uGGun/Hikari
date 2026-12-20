package app.hikari.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.util.Calendar
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

enum class ThemeMode(val title: String) { DARK("Тёмная"), LIGHT("Светлая"), SYSTEM("Как в системе"), SCHEDULE("По расписанию") }

enum class ShortsCaptionStyle(val title: String) {
    HIGHLIGHT("Караоке"), CLASSIC("Классика"), WORD("По слову"), NEON("Неон"),
}

enum class ShortsTitleMode(val storageId: String, val title: String, val description: String) {
    ONGOING("ongoing", "Онгоинги", "Тайтлы, которые сейчас выходят."),
    BEST("best", "Лучшее", "Тайтлы с высокими оценками в каталоге."),
    RANDOM("random", "Случайное", "Случайные тайтлы из каталога, не только из истории."),
}

const val DEFAULT_CAPTION_HEIGHT = 8

enum class ExtensionInstallerMode(val title: String, val description: String) {
    PRIVATE("Внутри Hikari", "Быстро и без запросов Android. Расширения видны только в Hikari"),
    SYSTEM("Установщик Android", "Android спросит подтверждение. Расширения будут доступны и другим приложениям"),
}

/** Where the torrents of torrent extensions are played from. */
enum class TorrentMode(val title: String) {
    /** TorrServer inside Hikari: started when a torrent is played. */
    BUILT_IN("Встроенный"),

    /** The user's own TorrServer (a TV box, a computer at home) at [AppSettings.torrentAddress]. */
    REMOTE("Свой сервер"),
    OFF("Выключен"),
}

enum class LibrarySort(val title: String) { RECENT("Недавно смотрел"), TITLE("По названию"), ADDED("По дате добавления"), UNSEEN("Новые серии"), SCORE("По оценке") }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val amoled: Boolean = false,
    val accent: Int = 0,
    /** The whole look of the interface («Тема»): colours, shapes, type, glass, motion and effects. */
    val theme: AppTheme = AppTheme(),
    /** [ThemeMode.SCHEDULE]: the app is dark from this hour… */
    val darkFromHour: Int = 21,
    /** …to this one (the next morning if it is smaller). */
    val darkToHour: Int = 7,
    /** «Мои темы»: looks kept by the user, the newest first. */
    val savedLooks: List<SavedLook> = emptyList(),
    /** Rows of «Главная» above the feed, in their order; the hidden ones are left out. */
    val homeSections: List<HomeSection> = HomeSection.DEFAULT,
    /** Size of the posters in the grids. */
    val cardSize: CardSize = CardSize.MEDIUM,
    /** The score on the posters of the catalogue. */
    val posterScore: Boolean = true,
    /** The line under the poster titles: kind and year, episodes, sources. */
    val posterSubtitle: Boolean = true,
    /** «Сетка и карточки»: posters in a row, the gaps and edges, the shape of the posters and their titles. */
    val grid: GridLook = GridLook(),
    val coverAccent: Boolean = true,
    /** «Страница аниме» of the theme studio. */
    val details: DetailsLook = DetailsLook(),
    /** «Тема и раскладка → Фильтры»: where the filters of «Главная» are, and the corner of the floating button. */
    val filterPlacement: FilterPlacement = FilterPlacement.ROW,
    val filterCorner: FabCorner = FabCorner.BOTTOM_END,
    val showNsfw: Boolean = false,
    val languages: Set<String> = DEFAULT_LANGUAGES,
    val librarySort: LibrarySort = LibrarySort.RECENT,
    /** Show watched episodes out of the known total below each library poster. */
    val libraryShowProgress: Boolean = false,
    /** Allow horizontal swipes to switch between library list tabs. */
    val libraryTabSwipes: Boolean = true,
    val historySort: HistorySort = HistorySort.RECENT,
    /** Hidden tabs of «Библиотека»: [app.hikari.ui.favorites.TAB_ALL], [app.hikari.ui.favorites.TAB_NONE], [app.hikari.ui.favorites.tabKey]. */
    val libraryHiddenTabs: Set<String> = emptySet(),
    val seekStepSec: Int = 10,
    val skipStepSec: Int = 85,
    /** Openings and endings are looked up in AniSkip when the source does not mark them. */
    val aniSkip: Boolean = true,
    /** Openings (and recaps) are skipped without a tap: a short countdown that can be cancelled. */
    val autoSkipOpening: Boolean = false,
    /** Endings are skipped without a tap (with «Следующая серия сама» the next episode is offered instead). */
    val autoSkipEnding: Boolean = false,
    val autoplayNext: Boolean = true,
    val autoPip: Boolean = true,
    val markSeenPercent: Int = 90,
    val defaultSpeed: Float = 1f,
    val subtitleScale: Float = 1f,
    /** Vertical swipe on the left half changes the brightness (the right half if [swapLevelSides]). */
    val gestureBrightness: Boolean = true,
    /** Vertical swipe on the right half changes the volume (the left half if [swapLevelSides]). */
    val gestureVolume: Boolean = true,
    val swapLevelSides: Boolean = false,
    /** Horizontal swipe seeks; a swipe across the whole screen moves by [swipeSeekRangeSec]. */
    val swipeSeek: Boolean = true,
    val swipeSeekRangeSec: Int = 90,
    val doubleTapSides: TapAction = TapAction.Seek,
    val doubleTapCenter: TapAction = TapAction.PlayPause,
    /** Controls hide after this many ms without touches; 0 — never. */
    val controlsHideMs: Int = 3500,
    val controlsScale: Float = 1f,
    /** Time shows what is left instead of «position / duration». */
    val showRemaining: Boolean = false,
    val showBack: Boolean = true,
    val showTitle: Boolean = true,
    val showSeekBar: Boolean = true,
    val playerLayout: PlayerLayout = PlayerLayout.Default,
    /** Speed while the screen is held; 0 — holding does nothing. */
    val holdSpeed: Float = 2f,
    /** Frame format of the player: 0 — fit, 1 — fill (zoom), 2 — stretch. */
    val resizeMode: Int = 0,
    /** Zoom inside the Shorts video frame. */
    val shortsCropZoom: Float = 1f,
    /** Requested Shorts length, in seconds. Supported values are 30, 60, 120 and 300. */
    val shortsDurationSeconds: Int = 60,
    val shortsTitleMode: ShortsTitleMode = ShortsTitleMode.RANDOM,
    /** The Shorts catalogue filter is independent of the home feed. Its listing comes from Shorts title mode. */
    val shortsFilter: app.hikari.catalog.CatalogFilter = app.hikari.catalog.CatalogFilter(),
    /** Extend the current video frame's colours into the empty areas around a Short. */
    val shortsAmbientLight: Boolean = false,
    val shortsCaptionModel: String = "off",
    val shortsCaptionStyle: ShortsCaptionStyle = ShortsCaptionStyle.HIGHLIGHT,
    val shortsCaptionHeight: Int = DEFAULT_CAPTION_HEIGHT,
    val pinnedSources: Set<String> = emptySet(),
    /** Pinned sources in the order the user arranged them (ids); new pins go to the end. */
    val pinnedOrder: List<String> = emptyList(),
    val hiddenSources: Set<String> = emptySet(),
    /** How «Мои источники» are grouped and sorted. */
    val sourcesSort: SourcesSort = SourcesSort.LANGUAGE,
    /** How what can be installed is grouped in «Расширения». */
    val addonsSort: AddonsSort = AddonsSort.REPO,
    /** Folded groups of the «Источники» screen (see [app.hikari.ui.browse.GroupKeys]). */
    val collapsedGroups: Set<String> = emptySet(),
    /** When each source was last opened (id → epoch ms), for «Недавние». */
    val sourceOpenedAt: Map<String, Long> = emptyMap(),
    val trustedExtensions: Set<String> = emptySet(),
    val searchHistory: List<String> = emptyList(),
    val onboardingDone: Boolean = false,
    val extensionInstaller: ExtensionInstallerMode = ExtensionInstallerMode.PRIVATE,
    val torrentMode: TorrentMode = TorrentMode.BUILT_IN,
    /** The port of the built-in TorrServer. */
    val torrentPort: Int = 8090,
    /** The user's own TorrServer: «192.168.1.5:8090». */
    val torrentAddress: String = "",
    /** Trackers added to every torrent of the built-in server, one per line. */
    val torrentTrackers: String = app.hikari.torrent.TorrServerClient.DEFAULT_TRACKERS,
    /** Minutes the built-in server keeps running after the player closes; 0 — until Hikari is closed. */
    val torrentStopMinutes: Int = 5,
    /** The memory the built-in server keeps the pieces in. */
    val torrentCacheMb: Int = 128,
    /** Peers the built-in server talks to at once: more — a faster start. */
    val torrentConnections: Int = 50,
    /** The built-in server seeds what it downloads while the episode plays. */
    val torrentUpload: Boolean = true,
    val searchGrouped: Boolean = true,
    /** Shikimori mirror for the home feed and anime pages. */
    val shikimoriMirror: String = app.hikari.catalog.Shikimori.DEFAULT_MIRROR,
    val homeFilter: app.hikari.catalog.CatalogFilter = app.hikari.catalog.CatalogFilter(),
    /** «Сеть»: DNS-over-HTTPS, a proxy, the WireGuard / AmneziaWG tunnel. */
    val network: app.hikari.net.NetSettings = app.hikari.net.NetSettings(),
    /** Show «Источники» (sources, extensions and modules) as a tab of the bottom bar. */
    val showSourcesTab: Boolean = false,
    /** Search the Shikimori catalogue (false) or the installed sources directly (true). */
    val searchInSources: Boolean = false,
    /** Sora module library page added with a sora://default_page link. */
    val moduleLibraryUrl: String? = null,
    /** Catalogue titles (ids) shown with the episodes of all found sources («Все»). */
    val allSourcesTitles: Set<String> = emptySet(),
    /** A title found in several sources is watched from the first pinned source that has it. */
    val preferPinnedSource: Boolean = true,
    /** Tabs of the bottom bar, in their order. */
    val tabs: List<AppTab> = AppTab.DEFAULT,
    /** The tab the app opens with. */
    val startTab: AppTab = AppTab.HOME,
    val navStyle: NavBarStyle = NavBarStyle.FLOATING,
    val navLabels: NavLabels = NavLabels.ALWAYS,
    /** Background check of the favourites for new episodes, hours; 0 — only by hand. */
    val updateIntervalHours: Int = 12,
    /** A system notification about new episodes found in the background. */
    val notifyNewEpisodes: Boolean = true,
    /** When «Уведомления» were opened last: newer episodes make the badge. */
    val updatesSeenAt: Long = 0,
    /** The page of «Активность» left last: 0 — «Новое», 1 — «История». */
    val activityPage: Int = 0,
    /** Swipe actions on anime cards in «Активность»; buttons in each card menu stay available. */
    val activityCardSwipes: Boolean = true,
    /** When the favourites were checked last. */
    val lastUpdateAt: Long = 0,
    /** Watched episodes are marked in the signed-in Shikimori account. */
    val shikimoriSync: Boolean = true,
    /** Where the anime page takes the description and genres from. */
    val infoSource: InfoSource = InfoSource.SHIKIMORI,
    /** Whose score the anime page shows and «По оценке» sorts by. */
    val scoreSource: RatingSource = RatingSource.SHIKIMORI,
    /** Watching leaves no trace: no history, no progress, no marks on Shikimori, no search history. */
    val incognito: Boolean = false,
    /** A daily backup is written into [backupFolder]. */
    val autoBackup: Boolean = false,
    /** Folder for the automatic backups (a document tree URI the app holds a permission for). */
    val backupFolder: String? = null,
    /** When a backup was made last (by hand or automatically). */
    val lastBackupAt: Long = 0,
) {
    /** Pinned sources in the user's order. */
    val pinnedIds: List<Long>
        get() {
            val ordered = pinnedOrder.filter { it in pinnedSources }
            return (ordered + (pinnedSources - ordered.toSet()).sorted()).mapNotNull { it.toLongOrNull() }
        }

    /** [startTab] if it is on the bar, else the first tab. */
    val effectiveStartTab: AppTab
        get() = startTab.takeIf { it in tabs }
            // «Уведомления» / «История» merged into «Активность».
            ?: AppTab.ACTIVITY.takeIf { (startTab == AppTab.UPDATES || startTab == AppTab.HISTORY) && it in tabs }
            ?: tabs.first()

    companion object {
        val DEFAULT_LANGUAGES = setOf("all", "ru", "en", "ja")
    }
}

/** Background check intervals, hours (0 — only by hand). */
val UPDATE_INTERVALS = listOf(0, 3, 6, 12, 24)

/** Whether these settings make the app dark now; [systemDark] — the system is dark. */
fun AppSettings.isDark(systemDark: Boolean, hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): Boolean =
    when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.SCHEDULE -> isNightHour(hour, darkFromHour, darkToHour)
    }

/** The bars, «Главная», the poster grid and the player buttons of these settings, to keep with a look. */
fun AppSettings.lookLayout(): LookLayout = LookLayout(
    tabs = AppTab.encode(tabs),
    startTab = startTab.name,
    navStyle = navStyle.name,
    navLabels = navLabels.name,
    home = HomeSection.encode(homeSections),
    cardSize = cardSize.name,
    posterScore = posterScore,
    posterSubtitle = posterSubtitle,
    grid = grid,
    player = playerLayout.encode(),
    showBack = showBack,
    showTitle = showTitle,
    showSeekBar = showSeekBar,
)

class SettingsRepository(context: Context, private val scope: CoroutineScope) {
    private object K {
        val theme = stringPreferencesKey("theme")
        val amoled = booleanPreferencesKey("amoled")
        val accent = intPreferencesKey("accent")
        val appTheme = stringPreferencesKey("app_theme")
        val darkFrom = intPreferencesKey("dark_from_hour")
        val darkTo = intPreferencesKey("dark_to_hour")
        val savedLooks = stringPreferencesKey("saved_looks")
        val homeSections = stringPreferencesKey("home_sections")
        val cardSize = stringPreferencesKey("card_size")
        val posterScore = booleanPreferencesKey("poster_score")
        val posterSubtitle = booleanPreferencesKey("poster_subtitle")
        val grid = stringPreferencesKey("grid_look")
        val coverAccent = booleanPreferencesKey("cover_accent")
        val detailsLook = stringPreferencesKey("details_look")
        val filterPlacement = stringPreferencesKey("filter_placement")
        val filterCorner = stringPreferencesKey("filter_corner")
        val nsfw = booleanPreferencesKey("show_nsfw")
        val languages = stringSetPreferencesKey("languages")
        val librarySort = stringPreferencesKey("library_sort")
        val libraryShowProgress = booleanPreferencesKey("library_show_progress")
        val libraryTabSwipes = booleanPreferencesKey("library_tab_swipes")
        val historySort = stringPreferencesKey("history_sort")
        val libraryHidden = stringSetPreferencesKey("library_hidden_tabs")
        val seek = intPreferencesKey("seek_step")
        val skip = intPreferencesKey("skip_step")
        val aniSkip = booleanPreferencesKey("aniskip")
        /** One switch for both once; now the openings', the endings follow it until set on their own. */
        val autoSkip = booleanPreferencesKey("auto_skip")
        val autoSkipEnding = booleanPreferencesKey("auto_skip_ending")
        val autoplay = booleanPreferencesKey("autoplay_next")
        val pip = booleanPreferencesKey("auto_pip")
        val markSeen = intPreferencesKey("mark_seen_percent")
        val speed = floatPreferencesKey("default_speed")
        val subScale = floatPreferencesKey("subtitle_scale")
        val gestureLevels = booleanPreferencesKey("gesture_levels")
        val gestureBrightness = booleanPreferencesKey("gesture_brightness")
        val gestureVolume = booleanPreferencesKey("gesture_volume")
        val swapLevels = booleanPreferencesKey("swap_level_sides")
        val swipeSeek = booleanPreferencesKey("swipe_seek")
        val swipeRange = intPreferencesKey("swipe_seek_range")
        val tapSides = stringPreferencesKey("double_tap_sides")
        val tapCenter = stringPreferencesKey("double_tap_center")
        val hideMs = intPreferencesKey("controls_hide_ms")
        val controlsScale = floatPreferencesKey("controls_scale")
        val remaining = booleanPreferencesKey("show_remaining")
        val showBack = booleanPreferencesKey("show_back")
        val showTitle = booleanPreferencesKey("show_title")
        val showSeekBar = booleanPreferencesKey("show_seek_bar")
        val playerLayout = stringPreferencesKey("player_layout")
        val holdSpeed = floatPreferencesKey("hold_speed")
        val resizeMode = intPreferencesKey("resize_mode")
        val shortsCropZoom = floatPreferencesKey("shorts_crop_zoom")
        val shortsDurationSeconds = intPreferencesKey("shorts_duration_seconds")
        val shortsTitleMode = stringPreferencesKey("shorts_title_mode")
        val shortsFilter = stringPreferencesKey("shorts_filter")
        // Preserve the user's existing Shorts background preference on upgrade.
        val shortsAmbientLight = booleanPreferencesKey("shorts_blend_background")
        val shortsCaptionModel = stringPreferencesKey("shorts_caption_model")
        val shortsCaptionStyle = stringPreferencesKey("shorts_caption_style")
        val shortsCaptionHeight = intPreferencesKey("shorts_caption_height")
        val pinned = stringSetPreferencesKey("pinned_sources")
        val pinnedOrder = stringPreferencesKey("pinned_order")
        val sourcesSort = stringPreferencesKey("sources_sort")
        val addonsSort = stringPreferencesKey("addons_sort")
        val collapsed = stringSetPreferencesKey("collapsed_groups")
        val sourceOpened = stringPreferencesKey("source_opened")
        val hidden = stringSetPreferencesKey("hidden_sources")
        val trusted = stringSetPreferencesKey("trusted_extensions")
        val searchHistory = stringPreferencesKey("search_history")
        val onboarding = booleanPreferencesKey("onboarding_done")
        val installer = stringPreferencesKey("extension_installer")
        val torrentMode = stringPreferencesKey("torrent_mode")
        val torrentPort = intPreferencesKey("torrent_port")
        val torrentAddress = stringPreferencesKey("torrent_address")
        val torrentTrackers = stringPreferencesKey("torrent_trackers")
        val torrentStop = intPreferencesKey("torrent_stop_minutes")
        val torrentCache = intPreferencesKey("torrent_cache_mb")
        val torrentConnections = intPreferencesKey("torrent_connections")
        val torrentUpload = booleanPreferencesKey("torrent_upload")
        val searchGrouped = booleanPreferencesKey("search_grouped")
        val mirror = stringPreferencesKey("shikimori_mirror")
        val homeFilter = stringPreferencesKey("home_filter")
        val network = stringPreferencesKey("network")
        val sourcesTab = booleanPreferencesKey("show_sources_tab")
        val searchInSources = booleanPreferencesKey("search_in_sources")
        val moduleLibrary = stringPreferencesKey("module_library_url")
        val allSources = stringSetPreferencesKey("all_sources_titles")
        val preferPinned = booleanPreferencesKey("prefer_pinned_source")
        val tabs = stringPreferencesKey("tabs")
        /** The tabs since «Активность»: the old [tabs] are migrated once. */
        val tabs2 = stringPreferencesKey("tabs_v2")
        val activityPage = intPreferencesKey("activity_page")
        val activityCardSwipes = booleanPreferencesKey("activity_card_swipes")
        val startTab = stringPreferencesKey("start_tab")
        val navStyle = stringPreferencesKey("nav_style")
        val navLabels = stringPreferencesKey("nav_labels")
        val updateInterval = intPreferencesKey("update_interval_hours")
        val notifyEpisodes = booleanPreferencesKey("notify_new_episodes")
        val updatesSeenAt = longPreferencesKey("updates_seen_at")
        val lastUpdateAt = longPreferencesKey("last_update_at")
        val shikimoriSync = booleanPreferencesKey("shikimori_sync")
        val infoSource = stringPreferencesKey("info_source")
        val scoreSource = stringPreferencesKey("score_source")
        val incognito = booleanPreferencesKey("incognito")
        val autoBackup = booleanPreferencesKey("auto_backup")
        val backupFolder = stringPreferencesKey("backup_folder")
        val lastBackupAt = longPreferencesKey("last_backup_at")
    }

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    private val store = PreferenceDataStoreFactory.create(
        produceFile = { context.preferencesDataStoreFile("settings") },
    )

    private val values = MutableStateFlow(AppSettings())
    private val loaded = CompletableDeferred<Unit>()
    private val readOnly: StateFlow<AppSettings> = values.asStateFlow()

    /**
     * The file is read on a background thread, so creating the repository (in Application.onCreate) does not
     * wait for the disk. [state] and [current] still never show the defaults instead of the stored values:
     * until the first read they wait for it. Code that can wait without blocking uses [awaitLoaded].
     */
    val state: StateFlow<AppSettings>
        get() {
            if (!loaded.isCompleted) runBlocking { loaded.await() }
            return readOnly
        }

    val current: AppSettings get() = state.value

    /** True once the file has been read: [state] and [current] no longer wait. */
    val isLoaded: Boolean get() = loaded.isCompleted

    suspend fun awaitLoaded() = loaded.await()

    init {
        scope.launch(Dispatchers.IO) {
            try {
                store.data.collect { p ->
                    values.value = p.toSettings()
                    loaded.complete(Unit)
                }
            } catch (e: Throwable) {
                // The waiters get the error of the read (as the old blocking read threw it) instead of waiting forever.
                loaded.completeExceptionally(e)
                throw e
            }
        }
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            themeMode = this[K.theme]?.let { v -> ThemeMode.entries.firstOrNull { it.name == v } } ?: d.themeMode,
            amoled = this[K.amoled] ?: d.amoled,
            accent = this[K.accent] ?: d.accent,
            theme = theme(),
            darkFromHour = this[K.darkFrom]?.coerceIn(0, 23) ?: d.darkFromHour,
            darkToHour = this[K.darkTo]?.coerceIn(0, 23) ?: d.darkToHour,
            savedLooks = SavedLooks.decode(this[K.savedLooks]),
            homeSections = HomeSection.decode(this[K.homeSections]),
            cardSize = this[K.cardSize]?.let { v -> CardSize.entries.firstOrNull { it.name == v } } ?: d.cardSize,
            posterScore = this[K.posterScore] ?: d.posterScore,
            posterSubtitle = this[K.posterSubtitle] ?: d.posterSubtitle,
            grid = GridLook.decode(this[K.grid]),
            coverAccent = this[K.coverAccent] ?: d.coverAccent,
            details = DetailsLook.decode(this[K.detailsLook], this[K.coverAccent]),
            filterPlacement = this[K.filterPlacement]?.let { v -> FilterPlacement.entries.firstOrNull { it.name == v } } ?: d.filterPlacement,
            filterCorner = this[K.filterCorner]?.let { v -> FabCorner.entries.firstOrNull { it.name == v } } ?: d.filterCorner,
            showNsfw = this[K.nsfw] ?: d.showNsfw,
            languages = this[K.languages] ?: d.languages,
            librarySort = this[K.librarySort]?.let { v -> LibrarySort.entries.firstOrNull { it.name == v } } ?: d.librarySort,
            libraryShowProgress = this[K.libraryShowProgress] ?: d.libraryShowProgress,
            libraryTabSwipes = this[K.libraryTabSwipes] ?: d.libraryTabSwipes,
            historySort = this[K.historySort]?.let { v -> HistorySort.entries.firstOrNull { it.name == v } } ?: d.historySort,
            libraryHiddenTabs = this[K.libraryHidden] ?: d.libraryHiddenTabs,
            seekStepSec = this[K.seek] ?: d.seekStepSec,
            skipStepSec = this[K.skip] ?: d.skipStepSec,
            aniSkip = this[K.aniSkip] ?: d.aniSkip,
            autoSkipOpening = this[K.autoSkip] ?: d.autoSkipOpening,
            autoSkipEnding = this[K.autoSkipEnding] ?: this[K.autoSkip] ?: d.autoSkipEnding,
            autoplayNext = this[K.autoplay] ?: d.autoplayNext,
            autoPip = this[K.pip] ?: d.autoPip,
            markSeenPercent = this[K.markSeen] ?: d.markSeenPercent,
            defaultSpeed = this[K.speed] ?: d.defaultSpeed,
            subtitleScale = this[K.subScale] ?: d.subtitleScale,
            gestureBrightness = this[K.gestureBrightness] ?: this[K.gestureLevels] ?: d.gestureBrightness,
            gestureVolume = this[K.gestureVolume] ?: this[K.gestureLevels] ?: d.gestureVolume,
            swapLevelSides = this[K.swapLevels] ?: d.swapLevelSides,
            swipeSeek = this[K.swipeSeek] ?: d.swipeSeek,
            swipeSeekRangeSec = this[K.swipeRange]?.coerceIn(10, 3600) ?: d.swipeSeekRangeSec,
            doubleTapSides = this[K.tapSides]?.let { v -> TapAction.entries.firstOrNull { it.name == v } } ?: d.doubleTapSides,
            doubleTapCenter = this[K.tapCenter]?.let { v -> TapAction.entries.firstOrNull { it.name == v } } ?: d.doubleTapCenter,
            controlsHideMs = this[K.hideMs]?.coerceAtLeast(0) ?: d.controlsHideMs,
            controlsScale = this[K.controlsScale]?.coerceIn(0.6f, 1.6f) ?: d.controlsScale,
            showRemaining = this[K.remaining] ?: d.showRemaining,
            showBack = this[K.showBack] ?: d.showBack,
            showTitle = this[K.showTitle] ?: d.showTitle,
            showSeekBar = this[K.showSeekBar] ?: d.showSeekBar,
            playerLayout = PlayerLayout.decode(this[K.playerLayout]),
            holdSpeed = this[K.holdSpeed] ?: d.holdSpeed,
            resizeMode = this[K.resizeMode]?.coerceIn(0, 2) ?: d.resizeMode,
            shortsCropZoom = this[K.shortsCropZoom]?.takeIf { it.isFinite() }?.coerceIn(1f, 1.6f) ?: d.shortsCropZoom,
            shortsDurationSeconds = this[K.shortsDurationSeconds]
                ?.takeIf { it in SHORTS_LENGTHS_SECONDS } ?: d.shortsDurationSeconds,
            shortsTitleMode = ShortsTitleMode.entries.firstOrNull { it.storageId == this[K.shortsTitleMode] }
                ?: d.shortsTitleMode,
            shortsFilter = decodeShortsFilter(this[K.shortsFilter]),
            shortsAmbientLight = this[K.shortsAmbientLight] ?: d.shortsAmbientLight,
            shortsCaptionModel = this[K.shortsCaptionModel] ?: d.shortsCaptionModel,
            shortsCaptionStyle = ShortsCaptionStyle.entries.firstOrNull { it.name == this[K.shortsCaptionStyle] }
                ?: d.shortsCaptionStyle,
            shortsCaptionHeight = this[K.shortsCaptionHeight]?.coerceIn(0, 100) ?: d.shortsCaptionHeight,
            pinnedSources = this[K.pinned] ?: d.pinnedSources,
            pinnedOrder = this[K.pinnedOrder]?.split(',')?.filter { it.isNotBlank() } ?: d.pinnedOrder,
            sourcesSort = this[K.sourcesSort]?.let { v -> SourcesSort.entries.firstOrNull { it.name == v } } ?: d.sourcesSort,
            addonsSort = this[K.addonsSort]?.let { v -> AddonsSort.entries.firstOrNull { it.name == v } } ?: d.addonsSort,
            collapsedGroups = this[K.collapsed] ?: d.collapsedGroups,
            sourceOpenedAt = this[K.sourceOpened]?.let(::decodeOpened) ?: d.sourceOpenedAt,
            hiddenSources = this[K.hidden] ?: d.hiddenSources,
            trustedExtensions = this[K.trusted] ?: d.trustedExtensions,
            searchHistory = this[K.searchHistory]?.split('\n')?.filter { it.isNotBlank() } ?: d.searchHistory,
            onboardingDone = this[K.onboarding] ?: d.onboardingDone,
            extensionInstaller = this[K.installer]?.let { v -> ExtensionInstallerMode.entries.firstOrNull { it.name == v } } ?: d.extensionInstaller,
            torrentMode = this[K.torrentMode]?.let { v -> TorrentMode.entries.firstOrNull { it.name == v } } ?: d.torrentMode,
            torrentPort = this[K.torrentPort]?.takeIf { it in 1024..65535 } ?: d.torrentPort,
            torrentAddress = this[K.torrentAddress] ?: d.torrentAddress,
            torrentTrackers = this[K.torrentTrackers]?.takeIf { it.isNotBlank() } ?: d.torrentTrackers,
            torrentStopMinutes = this[K.torrentStop]?.coerceAtLeast(0) ?: d.torrentStopMinutes,
            torrentCacheMb = this[K.torrentCache]?.coerceIn(32, 1024) ?: d.torrentCacheMb,
            torrentConnections = this[K.torrentConnections]?.coerceIn(10, 200) ?: d.torrentConnections,
            torrentUpload = this[K.torrentUpload] ?: d.torrentUpload,
            searchGrouped = this[K.searchGrouped] ?: d.searchGrouped,
            shikimoriMirror = this[K.mirror]?.takeIf { it.isNotBlank() } ?: d.shikimoriMirror,
            homeFilter = this[K.homeFilter]?.let { v ->
                runCatching { json.decodeFromString<app.hikari.catalog.CatalogFilter>(v) }.getOrNull()
            } ?: d.homeFilter,
            network = decodeNetwork(this[K.network]),
            showSourcesTab = this[K.sourcesTab] ?: d.showSourcesTab,
            searchInSources = this[K.searchInSources] ?: d.searchInSources,
            moduleLibraryUrl = this[K.moduleLibrary]?.takeIf { it.isNotBlank() },
            allSourcesTitles = this[K.allSources] ?: d.allSourcesTitles,
            preferPinnedSource = this[K.preferPinned] ?: d.preferPinnedSource,
            tabs = AppTab.decode(this[K.tabs2] ?: AppTab.migrate(this[K.tabs])),
            startTab = this[K.startTab]?.let { v -> AppTab.entries.firstOrNull { it.name == v } } ?: d.startTab,
            navStyle = this[K.navStyle]?.let { v -> NavBarStyle.entries.firstOrNull { it.name == v } } ?: d.navStyle,
            navLabels = this[K.navLabels]?.let { v -> NavLabels.entries.firstOrNull { it.name == v } } ?: d.navLabels,
            updateIntervalHours = this[K.updateInterval]?.takeIf { it in UPDATE_INTERVALS } ?: d.updateIntervalHours,
            notifyNewEpisodes = this[K.notifyEpisodes] ?: d.notifyNewEpisodes,
            updatesSeenAt = this[K.updatesSeenAt] ?: d.updatesSeenAt,
            activityPage = this[K.activityPage] ?: d.activityPage,
            activityCardSwipes = this[K.activityCardSwipes] ?: d.activityCardSwipes,
            lastUpdateAt = this[K.lastUpdateAt] ?: d.lastUpdateAt,
            shikimoriSync = this[K.shikimoriSync] ?: d.shikimoriSync,
            infoSource = this[K.infoSource]?.let { v -> InfoSource.entries.firstOrNull { it.name == v } } ?: d.infoSource,
            scoreSource = this[K.scoreSource]?.let { v -> RatingSource.entries.firstOrNull { it.name == v } } ?: d.scoreSource,
            incognito = this[K.incognito] ?: d.incognito,
            autoBackup = this[K.autoBackup] ?: d.autoBackup,
            backupFolder = this[K.backupFolder]?.takeIf { it.isNotBlank() },
            lastBackupAt = this[K.lastBackupAt] ?: d.lastBackupAt,
        )
    }

    private fun edit(block: (MutablePreferences) -> Unit) {
        scope.launch { store.edit(block) }
    }

    suspend fun editNow(block: (MutablePreferences) -> Unit) {
        store.edit(block)
    }

    fun setThemeMode(v: ThemeMode) = edit { it[K.theme] = v.name }
    fun setAmoled(v: Boolean) = edit { it[K.amoled] = v }
    /** One of the [ClassicAccents]: the theme takes it for both modes. */
    fun setAccent(v: Int) = edit { p ->
        val a = ClassicAccents.getOrElse(v) { ClassicAccents[0] }
        p[K.accent] = v
        p[K.appTheme] = p.theme().copy(accent = a.dark, accentLight = a.light, wallpaper = false).toJson()
    }

    fun setTheme(v: AppTheme) = edit { it[K.appTheme] = v.toJson() }

    /** Changes the stored theme in one transaction, so quick edits in a row are never lost. */
    fun updateTheme(block: (AppTheme) -> AppTheme) = edit { p -> p[K.appTheme] = block(p.theme()).toJson() }

    /** Back to the look Hikari always had. */
    fun resetTheme() = edit {
        it.remove(K.appTheme)
        it.remove(K.accent)
    }

    fun setDarkHours(from: Int, to: Int) = edit {
        it[K.darkFrom] = from.coerceIn(0, 23)
        it[K.darkTo] = to.coerceIn(0, 23)
    }

    fun setHomeSections(v: List<HomeSection>) = edit { it[K.homeSections] = HomeSection.encode(v) }
    fun setCardSize(v: CardSize) = edit { it[K.cardSize] = v.name }
    fun setPosterScore(v: Boolean) = edit { it[K.posterScore] = v }
    fun setPosterSubtitle(v: Boolean) = edit { it[K.posterSubtitle] = v }

    /** «Сетка и карточки»; the grid Hikari always had is kept as nothing. */
    fun setGrid(v: GridLook) = edit { p -> putGrid(p, v) }

    /** Everything the theme studio changes, in one transaction: the theme and the layout come back together. */
    fun setStudioLook(look: StudioLook) = edit { p ->
        p[K.appTheme] = look.theme.toJson()
        putGrid(p, look.grid)
        p[K.posterScore] = look.posterScore
        p[K.posterSubtitle] = look.posterSubtitle
        p[K.homeSections] = HomeSection.encode(look.home)
        p[K.navStyle] = look.navStyle.name
        p[K.navLabels] = look.navLabels.name
        p[K.detailsLook] = look.details.encode()
        p[K.filterPlacement] = look.filters.name
    }

    fun setFilterCorner(v: FabCorner) = edit { it[K.filterCorner] = v.name }

    /** «Страница аниме», changed right on the page. */
    fun setDetailsLook(v: DetailsLook) = edit { it[K.detailsLook] = v.encode() }

    /** The grid with the score and the line of the posters, at once: the editor of the grid undoes them together. */
    fun setGridLook(grid: GridLook, score: Boolean, subtitle: Boolean) = edit { p ->
        putGrid(p, grid)
        p[K.posterScore] = score
        p[K.posterSubtitle] = subtitle
    }

    private fun putGrid(p: MutablePreferences, v: GridLook) {
        val g = v.normalized()
        if (g == GridLook()) p.remove(K.grid) else p[K.grid] = g.encode()
    }

    /**
     * Keeps [theme] (the current one if null) in «Мои темы» as [name]; with [withLayout] the bars, «Главная»
     * and the player buttons too. A look of the same name is replaced; the oldest ones go past [SavedLooks.MAX].
     */
    fun saveLook(name: String, withLayout: Boolean, theme: AppTheme? = null, now: Long = System.currentTimeMillis()) = edit { p ->
        val s = p.toSettings()
        val t = theme?.normalized() ?: s.theme
        val title = name.trim().take(AppTheme.MAX_NAME).ifBlank { t.name }
        val look = SavedLook(title, t.copy(name = title), if (withLayout) s.lookLayout() else null, now)
        val rest = s.savedLooks.filterNot { it.name.equals(title, ignoreCase = true) }
        p[K.savedLooks] = SavedLooks.encode(listOf(look) + rest)
    }

    fun deleteLook(name: String) = edit { p ->
        val left = SavedLooks.decode(p[K.savedLooks]).filterNot { it.name == name }
        if (left.isEmpty()) p.remove(K.savedLooks) else p[K.savedLooks] = SavedLooks.encode(left)
    }

    /** Puts a look of «Мои темы» on: its theme and, if it was kept with one, its layout. */
    fun applyLook(look: SavedLook) = edit { p ->
        p[K.appTheme] = look.theme.toJson()
        val l = look.layout ?: return@edit
        l.tabs?.let { p[K.tabs2] = AppTab.encode(AppTab.normalize(AppTab.decode(it))) }
        l.startTab?.let { v -> if (AppTab.entries.any { it.name == v }) p[K.startTab] = v }
        l.navStyle?.let { v -> if (NavBarStyle.entries.any { it.name == v }) p[K.navStyle] = v }
        l.navLabels?.let { v -> if (NavLabels.entries.any { it.name == v }) p[K.navLabels] = v }
        l.home?.let { p[K.homeSections] = HomeSection.encode(HomeSection.decode(it)) }
        l.cardSize?.let { v -> if (CardSize.entries.any { it.name == v }) p[K.cardSize] = v }
        l.posterScore?.let { p[K.posterScore] = it }
        l.posterSubtitle?.let { p[K.posterSubtitle] = it }
        l.grid?.let { putGrid(p, it) }
        l.player?.let { p[K.playerLayout] = PlayerLayout.decode(it).encode() }
        l.showBack?.let { p[K.showBack] = it }
        l.showTitle?.let { p[K.showTitle] = it }
        l.showSeekBar?.let { p[K.showSeekBar] = it }
    }

    /** The stored theme; before themes there was only an accent. */
    private fun Preferences.theme(): AppTheme =
        this[K.appTheme]?.let { AppTheme.fromJson(it) } ?: AppTheme.classic(this[K.accent] ?: 0)
    fun setCoverAccent(v: Boolean) = edit { it[K.coverAccent] = v }
    fun setShowNsfw(v: Boolean) = edit { it[K.nsfw] = v }
    fun setLanguages(v: Set<String>) = edit { it[K.languages] = v }
    fun toggleLanguage(lang: String) = edit {
        val cur = it[K.languages] ?: AppSettings.DEFAULT_LANGUAGES
        it[K.languages] = if (lang in cur) cur - lang else cur + lang
    }
    fun setLibrarySort(v: LibrarySort) = edit { it[K.librarySort] = v.name }
    fun setLibraryShowProgress(v: Boolean) = edit { it[K.libraryShowProgress] = v }
    fun setLibraryTabSwipes(v: Boolean) = edit { it[K.libraryTabSwipes] = v }
    fun setHistorySort(v: HistorySort) = edit { it[K.historySort] = v.name }
    fun setLibraryTabHidden(key: String, hidden: Boolean) = edit {
        val current = it[K.libraryHidden].orEmpty()
        it[K.libraryHidden] = if (hidden) current + key else current - key
    }
    fun setSeekStep(v: Int) = edit { it[K.seek] = v }
    fun setSkipStep(v: Int) = edit { it[K.skip] = v }
    fun setAniSkip(v: Boolean) = edit { it[K.aniSkip] = v }
    fun setAutoSkipOpening(v: Boolean) = edit {
        // The endings keep what the old common switch said.
        if (it[K.autoSkipEnding] == null) it[K.autoSkip]?.let { old -> it[K.autoSkipEnding] = old }
        it[K.autoSkip] = v
    }

    fun setAutoSkipEnding(v: Boolean) = edit { it[K.autoSkipEnding] = v }
    fun setAutoplayNext(v: Boolean) = edit { it[K.autoplay] = v }
    fun setAutoPip(v: Boolean) = edit { it[K.pip] = v }
    fun setMarkSeenPercent(v: Int) = edit { it[K.markSeen] = v }
    fun setDefaultSpeed(v: Float) = edit { it[K.speed] = v }
    fun setSubtitleScale(v: Float) = edit { it[K.subScale] = v }
    fun setGestureBrightness(v: Boolean) = edit { it[K.gestureBrightness] = v }
    fun setGestureVolume(v: Boolean) = edit { it[K.gestureVolume] = v }
    fun setSwapLevelSides(v: Boolean) = edit { it[K.swapLevels] = v }
    fun setSwipeSeek(v: Boolean) = edit { it[K.swipeSeek] = v }
    fun setSwipeSeekRange(sec: Int) = edit { it[K.swipeRange] = sec }
    fun setDoubleTapSides(v: TapAction) = edit { it[K.tapSides] = v.name }
    fun setDoubleTapCenter(v: TapAction) = edit { it[K.tapCenter] = v.name }
    fun setControlsHideMs(v: Int) = edit { it[K.hideMs] = v }
    fun setControlsScale(v: Float) = edit { it[K.controlsScale] = v }
    fun setShowRemaining(v: Boolean) = edit { it[K.remaining] = v }
    fun setShowBack(v: Boolean) = edit { it[K.showBack] = v }
    fun setShowTitle(v: Boolean) = edit { it[K.showTitle] = v }
    fun setShowSeekBar(v: Boolean) = edit { it[K.showSeekBar] = v }
    fun setPlayerLayout(v: PlayerLayout) = edit { it[K.playerLayout] = v.encode() }

    /** Buttons, the back button, title and seek bar as they were at first start. */
    fun resetPlayerLayout() = edit {
        it.remove(K.playerLayout)
        it.remove(K.showBack)
        it.remove(K.showTitle)
        it.remove(K.showSeekBar)
    }

    /** Every player setting (buttons, gestures, playback) back to the defaults. */
    fun resetPlayer() = edit {
        listOf(
            K.seek, K.skip, K.aniSkip, K.autoSkip, K.autoSkipEnding, K.autoplay, K.pip, K.markSeen, K.speed, K.subScale, K.gestureLevels, K.gestureBrightness,
            K.gestureVolume, K.swapLevels, K.swipeSeek, K.swipeRange, K.tapSides, K.tapCenter, K.hideMs,
            K.controlsScale, K.remaining, K.showBack, K.showTitle, K.showSeekBar, K.playerLayout, K.holdSpeed, K.resizeMode,
        ).forEach { key -> it.remove(key) }
    }
    fun setHoldSpeed(v: Float) = edit { it[K.holdSpeed] = v }
    fun setResizeMode(v: Int) = edit { it[K.resizeMode] = v.coerceIn(0, 2) }
    fun setShortsCropZoom(v: Float) = edit { it[K.shortsCropZoom] = v.takeIf { it.isFinite() }?.coerceIn(1f, 1.6f) ?: 1f }
    fun setShortsDurationSeconds(v: Int) = edit {
        it[K.shortsDurationSeconds] = v.takeIf { it in SHORTS_LENGTHS_SECONDS } ?: 60
    }
    fun setShortsTitleMode(v: ShortsTitleMode) = edit { it[K.shortsTitleMode] = v.storageId }

    private fun normalizeShortsFilter(v: app.hikari.catalog.CatalogFilter): app.hikari.catalog.CatalogFilter =
        v.applied().copy(listing = app.hikari.catalog.CatalogListing.ONGOING)

    private fun decodeShortsFilter(saved: String?): app.hikari.catalog.CatalogFilter =
        saved?.let { runCatching { normalizeShortsFilter(json.decodeFromString<app.hikari.catalog.CatalogFilter>(it)) }.getOrNull() }
            ?: app.hikari.catalog.CatalogFilter()

    fun setShortsFilter(filter: app.hikari.catalog.CatalogFilter) = edit {
        it[K.shortsFilter] = json.encodeToString(normalizeShortsFilter(filter))
    }

    /** Apply a complete gear draft once, without an intermediate feed using the old mode or filters. */
    fun setShortsFeedPrefs(mode: ShortsTitleMode, filter: app.hikari.catalog.CatalogFilter) = edit {
        it[K.shortsTitleMode] = mode.storageId
        it[K.shortsFilter] = json.encodeToString(normalizeShortsFilter(filter))
    }

    /** Include a quick genre and remove its opposite; don't overwrite other edits with an old snapshot. */
    fun toggleShortsGenre(id: Int) = edit {
        if (app.hikari.catalog.CatalogGenres.title(id) == null) return@edit
        val f = decodeShortsFilter(it[K.shortsFilter])
        val next = if (id in f.genres) f.copy(genres = f.genres - id)
        else f.copy(genres = f.genres + id, excludedGenres = f.excludedGenres - id)
        it[K.shortsFilter] = json.encodeToString(next)
    }

    fun setShortsAmbientLight(v: Boolean) = edit { it[K.shortsAmbientLight] = v }
    suspend fun setShortsCaptionModel(value: String) = editNow { it[K.shortsCaptionModel] = value }
    fun setShortsCaptionStyle(value: ShortsCaptionStyle) = edit { it[K.shortsCaptionStyle] = value.name }
    fun setShortsCaptionHeight(value: Int) = edit { it[K.shortsCaptionHeight] = value.coerceIn(0, 100) }
    fun setOnboardingDone() = edit { it[K.onboarding] = true }
    fun setExtensionInstaller(v: ExtensionInstallerMode) = edit { it[K.installer] = v.name }
    fun setTorrentMode(v: TorrentMode) = edit { it[K.torrentMode] = v.name }
    fun setTorrentPort(v: Int) = edit { it[K.torrentPort] = v.coerceIn(1024, 65535) }
    fun setTorrentAddress(v: String) = edit { it[K.torrentAddress] = v.trim() }

    /** Blank — back to the trackers Hikari comes with. */
    fun setTorrentTrackers(v: String) = edit { if (v.isBlank()) it.remove(K.torrentTrackers) else it[K.torrentTrackers] = v.trim() }
    fun setTorrentStopMinutes(v: Int) = edit { it[K.torrentStop] = v.coerceAtLeast(0) }
    fun setTorrentCacheMb(v: Int) = edit { it[K.torrentCache] = v.coerceIn(32, 1024) }
    fun setTorrentConnections(v: Int) = edit { it[K.torrentConnections] = v.coerceIn(10, 200) }
    fun setTorrentUpload(v: Boolean) = edit { it[K.torrentUpload] = v }
    fun setSearchGrouped(v: Boolean) = edit { it[K.searchGrouped] = v }
    fun setShikimoriMirror(v: String) = edit { it[K.mirror] = v }
    fun setHomeFilter(v: app.hikari.catalog.CatalogFilter) = edit { it[K.homeFilter] = json.encodeToString(v) }
    private fun decodeNetwork(saved: String?): app.hikari.net.NetSettings =
        saved?.let { runCatching { json.decodeFromString<app.hikari.net.NetSettings>(it) }.getOrNull() }
            ?: app.hikari.net.NetSettings()

    fun setNetwork(v: app.hikari.net.NetSettings) = edit { it[K.network] = json.encodeToString(v) }

    /** Merge a single settings action into the latest disk state, never an old UI snapshot. */
    fun updateNetwork(change: (app.hikari.net.NetSettings) -> app.hikari.net.NetSettings) = edit {
        it[K.network] = json.encodeToString(change(decodeNetwork(it[K.network])))
    }
    fun setShowSourcesTab(v: Boolean) = edit { it[K.sourcesTab] = v }
    fun setSearchInSources(v: Boolean) = edit { it[K.searchInSources] = v }
    fun setModuleLibraryUrl(v: String?) = edit { if (v.isNullOrBlank()) it.remove(K.moduleLibrary) else it[K.moduleLibrary] = v }

    fun setPreferPinnedSource(v: Boolean) = edit { it[K.preferPinned] = v }
    fun setTabs(v: List<AppTab>) = edit { it[K.tabs2] = AppTab.encode(AppTab.normalize(v)) }
    fun setStartTab(v: AppTab) = edit { it[K.startTab] = v.name }
    fun setNavStyle(v: NavBarStyle) = edit { it[K.navStyle] = v.name }
    fun setNavLabels(v: NavLabels) = edit { it[K.navLabels] = v.name }
    fun setUpdateInterval(hours: Int) = edit { it[K.updateInterval] = hours.takeIf { h -> h in UPDATE_INTERVALS } ?: 12 }
    fun setNotifyNewEpisodes(v: Boolean) = edit { it[K.notifyEpisodes] = v }
    fun setUpdatesSeenAt(v: Long) = edit { it[K.updatesSeenAt] = v }
    fun setActivityPage(v: Int) = edit { it[K.activityPage] = v }
    fun setActivityCardSwipes(v: Boolean) = edit { it[K.activityCardSwipes] = v }
    fun setLastUpdateAt(v: Long) = edit { it[K.lastUpdateAt] = v }
    fun setShikimoriSync(v: Boolean) = edit { it[K.shikimoriSync] = v }
    fun setInfoSource(v: InfoSource) = edit { it[K.infoSource] = v.name }
    fun setScoreSource(v: RatingSource) = edit { it[K.scoreSource] = v.name }
    fun setIncognito(v: Boolean) = edit { it[K.incognito] = v }
    fun setAutoBackup(v: Boolean) = edit { it[K.autoBackup] = v }
    fun setBackupFolder(v: String?) = edit { if (v.isNullOrBlank()) it.remove(K.backupFolder) else it[K.backupFolder] = v }
    fun setLastBackupAt(v: Long) = edit { it[K.lastBackupAt] = v }

    /** Waits for the write: the background job may end right after. */
    suspend fun saveLastBackupAt(v: Long) {
        store.edit { it[K.lastBackupAt] = v }
    }

    /** The bottom bar as it was at first start. */
    fun resetTabs() = edit {
        it.remove(K.tabs)
        it.remove(K.tabs2)
        it.remove(K.startTab)
        it.remove(K.navStyle)
        it.remove(K.navLabels)
    }

    fun setShowAllSources(animeId: Long, on: Boolean) = edit {
        val cur = it[K.allSources].orEmpty()
        val key = animeId.toString()
        if ((key in cur) != on) it[K.allSources] = if (on) cur + key else cur - key
    }

    fun togglePinned(sourceId: Long) = edit {
        val cur = it[K.pinned].orEmpty()
        val key = sourceId.toString()
        val order = it[K.pinnedOrder]?.split(',')?.filter { s -> s.isNotBlank() && s != key }.orEmpty()
        if (key in cur) {
            it[K.pinned] = cur - key
            it[K.pinnedOrder] = order.joinToString(",")
        } else {
            it[K.pinned] = cur + key
            // Pins saved before the order existed keep their place ahead of the new one.
            it[K.pinnedOrder] = (order + (cur - order.toSet()).sorted() + key).joinToString(",")
        }
    }

    /** The pinned sources in a new order (after dragging them in «Мои источники»). */
    fun setPinnedOrder(ids: List<Long>) = edit { it[K.pinnedOrder] = ids.joinToString(",") }

    fun setSourcesSort(v: SourcesSort) = edit { it[K.sourcesSort] = v.name }
    fun setAddonsSort(v: AddonsSort) = edit { it[K.addonsSort] = v.name }

    /** Folds or unfolds groups of the «Источники» screen. */
    fun setGroupsCollapsed(keys: Collection<String>, collapsed: Boolean) = edit {
        val cur = it[K.collapsed].orEmpty()
        it[K.collapsed] = if (collapsed) cur + keys else cur - keys.toSet()
    }

    fun markSourceOpened(sourceId: Long, now: Long = System.currentTimeMillis()) = edit {
        val cur = it[K.sourceOpened]?.let(::decodeOpened).orEmpty() + (sourceId.toString() to now)
        it[K.sourceOpened] = cur.entries.sortedByDescending { e -> e.value }.take(MAX_OPENED)
            .joinToString(";") { e -> "${e.key}=${e.value}" }
    }

    fun toggleHidden(sourceId: Long) = edit {
        val cur = it[K.hidden].orEmpty()
        val key = sourceId.toString()
        it[K.hidden] = if (key in cur) cur - key else cur + key
    }

    suspend fun trustExtension(key: String) = store.edit { it[K.trusted] = it[K.trusted].orEmpty() + key }

    fun addSearchQuery(query: String) = edit {
        if (it[K.incognito] == true) return@edit
        val q = query.trim()
        if (q.isEmpty()) return@edit
        val cur = it[K.searchHistory]?.split('\n')?.filter { s -> s.isNotBlank() }.orEmpty()
        it[K.searchHistory] = (listOf(q) + cur.filterNot { s -> s.equals(q, ignoreCase = true) }).take(12).joinToString("\n")
    }

    fun clearSearchHistory() = edit { it.remove(K.searchHistory) }

    /** Every saved setting with its type, for a backup. Device-bound values (the backup folder) are left out. */
    suspend fun exportJson(): JsonObject {
        val prefs = store.data.first().asMap()
        return buildJsonObject {
            for ((key, value) in prefs) {
                if (key.name in NOT_BACKED_UP) continue
                val entry = when (value) {
                    is Boolean -> buildJsonObject { put("t", "bool"); put("v", value) }
                    is Int -> buildJsonObject { put("t", "int"); put("v", value) }
                    is Long -> buildJsonObject { put("t", "long"); put("v", value) }
                    is Float -> buildJsonObject { put("t", "float"); put("v", value) }
                    is Double -> buildJsonObject { put("t", "double"); put("v", value) }
                    is String -> buildJsonObject { put("t", "string"); put("v", value) }
                    is Set<*> -> buildJsonObject {
                        put("t", "set")
                        put("v", JsonArray(value.map { JsonPrimitive(it.toString()) }))
                    }
                    else -> null
                } ?: continue
                put(key.name, entry)
            }
        }
    }

    /** Writes settings from [exportJson] over the current ones; keys missing in the backup stay as they are. */
    suspend fun importJson(o: JsonObject): Int {
        var count = 0
        store.edit { p ->
            for ((name, element) in o) {
                if (name in NOT_BACKED_UP) continue
                val e = element as? JsonObject ?: continue
                val v = e["v"] ?: continue
                val prim = v as? JsonPrimitive
                val done = when ((e["t"] as? JsonPrimitive)?.contentOrNull) {
                    "bool" -> prim?.booleanOrNull?.also { p[booleanPreferencesKey(name)] = it }
                    "int" -> prim?.intOrNull?.also { p[intPreferencesKey(name)] = it }
                    "long" -> prim?.longOrNull?.also { p[longPreferencesKey(name)] = it }
                    "float" -> prim?.floatOrNull?.also { p[floatPreferencesKey(name)] = it }
                    "double" -> prim?.doubleOrNull?.also { p[doublePreferencesKey(name)] = it }
                    "string" -> prim?.takeIf { it.isString }?.contentOrNull?.also { p[stringPreferencesKey(name)] = it }
                    "set" -> (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
                        ?.also { p[stringSetPreferencesKey(name)] = it }
                    else -> null
                }
                if (done != null) count++
            }
        }
        return count
    }

    private companion object {
        const val MAX_OPENED = 80
        val SHORTS_LENGTHS_SECONDS = setOf(30, 60, 120, 300)

        /** Device-bound values and retired settings that must not return through old backups. */
        val NOT_BACKED_UP = setOf("backup_folder", "last_backup_at", "auto_backup", "incognito", "player_engine")

        fun decodeOpened(raw: String): Map<String, Long> = raw.split(';').mapNotNull { part ->
            val id = part.substringBefore('=', "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            part.substringAfter('=').toLongOrNull()?.let { id to it }
        }.toMap()
    }
}

/** Grouping of «Мои источники». */
enum class SourcesSort(val title: String) {
    LANGUAGE("По языку"),
    REPO("По репозиториям"),
    NAME("По названию"),
    RECENT("Недавние"),
}

/** Grouping of what can be installed in «Расширения». */
enum class AddonsSort(val title: String) {
    REPO("По репозиториям"),
    LANGUAGE("По языку"),
    NAME("По названию"),
}
