package app.hikari.ui

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hikari.data.Motion
import app.hikari.data.ThemeCodes
import app.hikari.ui.browse.BrowseScreen
import app.hikari.ui.browse.ModuleInstallDialog
import app.hikari.ui.browse.ModuleLibraryScreen
import app.hikari.ui.favorites.FavoritesScreen
import app.hikari.ui.settings.ThemeEditorScreen
import app.hikari.ui.settings.ThemeImportDialog
import app.hikari.ui.theme.SeasonEffects
import app.hikari.ui.theme.corner
import kotlinx.coroutines.launch
import app.hikari.util.readableMessage
import app.hikari.ui.browse.ExtensionDetailsScreen
import app.hikari.ui.browse.HikariAddonDetailsScreen
import app.hikari.ui.browse.ReposScreen
import app.hikari.ui.browse.SoraAddonDetailsScreen
import app.hikari.ui.updates.UpdatesScreen
import app.hikari.ui.details.DetailsScreen
import app.hikari.ui.history.HistoryScreen
import app.hikari.ui.activity.ActivityPage
import app.hikari.ui.activity.ActivityScreen
import app.hikari.ui.home.HomeScreen
import app.hikari.ui.search.SearchScreen
import app.hikari.extension.ExtensionEvent
import app.hikari.ui.settings.AboutScreen
import app.hikari.ui.settings.JournalScreen
import app.hikari.ui.settings.SettingsScreen
import app.hikari.ui.settings.SettingsCategory
import app.hikari.ui.settings.OtherScreen
import app.hikari.ui.settings.TabsEditorScreen
import app.hikari.data.AppTab
import androidx.activity.compose.BackHandler
import app.hikari.ui.settings.SourcePreferencesScreen
import app.hikari.ui.source.SourceScreen
import app.hikari.ui.shorts.ShortsScreen
import app.hikari.ui.shorts.ShortsSession
import app.hikari.ui.theme.Hikari
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.materials.HazeMaterials
import dev.chrisbanes.haze.rememberHazeState
import kotlin.reflect.KClass
import app.hikari.catalog.ShikimoriAccount
import app.hikari.ui.favorites.ListsScreen

@Composable
fun HikariApp(crashLog: String?, deepLink: DeepLink?, onDeepLinkConsumed: () -> Unit) {
    val nav = rememberNavController()
    val hazeState = rememberHazeState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val container = app.hikari.container(context)
    val settingsRepo = container.settings
    val settings by settingsRepo.state.collectAsStateWithLifecycle()
    val shortsSession = remember(context) { ShortsSession(context, container) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val shortsTabAvailable = AppTab.SHORTS in settings.tabs
    LaunchedEffect(shortsSession, shortsTabAvailable) {
        if (shortsTabAvailable) shortsSession.start() else shortsSession.release()
    }
    DisposableEffect(shortsSession, lifecycleOwner, shortsTabAvailable) {
        shortsSession.setForeground(shortsTabAvailable && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> shortsSession.setForeground(shortsTabAvailable)
                Lifecycle.Event.ON_STOP -> shortsSession.setForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(shortsSession) { onDispose { shortsSession.release() } }
    // New episodes since «Уведомления» were opened last: the number on the tab.
    val unseenUpdates by remember(settings.updatesSeenAt) {
        app.hikari.container(context).library.episodeDao.observeUpdatesCount(settings.updatesSeenAt)
    }.collectAsStateWithLifecycle(initialValue = 0)
    val tabs = remember(settings.tabs, unseenUpdates) {
        tabs(settings.tabs).map { if (it.tab == AppTab.UPDATES || it.tab == AppTab.ACTIVITY) it.copy(badge = unseenUpdates) else it }
    }
    // The graph keeps the tab it was built with as its start: the start tab chosen now applies at the next launch.
    val startTab = rememberSaveable { settingsRepo.state.value.effectiveStartTab.name }
    val startRoute = remember { AppTab.valueOf(startTab).toTab().route }
    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    val currentTab = tabs.indexOfFirst { destination?.hasRoute(it.routeClass) == true }
    val showBar = currentTab >= 0
    fun hasTab(t: AppTab) = t in settings.tabs
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val extensions = app.hikari.container(context).extensions
        extensions.events.collect { event ->
            when (event) {
                is ExtensionEvent.Installed -> snackbar.showSnackbar(
                    "«${event.name}» ${if (event.updated) "обновлено" else "установлено"}",
                    withDismissAction = true,
                )
                is ExtensionEvent.NeedsTrust -> {
                    val r = snackbar.showSnackbar(
                        "«${event.name}» установлено, но подпись не совпадает с репозиторием. Подтвердите его в «Источниках»",
                        actionLabel = "Открыть",
                        duration = SnackbarDuration.Long,
                    )
                    if (r == SnackbarResult.ActionPerformed) nav.navigate(SourcesRoute(tab = 1))
                }
                is ExtensionEvent.Failed -> {
                    val r = snackbar.showSnackbar(
                        "«${event.name}» не установлено: ${event.message}",
                        actionLabel = "Журнал",
                        duration = SnackbarDuration.Long,
                    )
                    if (r == SnackbarResult.ActionPerformed) nav.navigate(JournalRoute)
                }
                is ExtensionEvent.NeedsInstallPermission -> {
                    val r = snackbar.showSnackbar(
                        "Чтобы установить «${event.name}», разрешите Hikari устанавливать приложения",
                        actionLabel = "Разрешить",
                        duration = SnackbarDuration.Long,
                    )
                    if (r == SnackbarResult.ActionPerformed) extensions.openInstallPermissionSettings()
                }
            }
        }
    }

    CompositionLocalProvider(
        LocalBottomBarPadding provides bottomBarSpace(settings.navStyle, navInset),
        LocalSnackbar provides snackbar,
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            // «Тема → Движение»: the transitions between screens, quicker or none at all.
            val motion = settings.theme.motion
            val still = motion == Motion.OFF
            NavHost(
                navController = nav,
                startDestination = startRoute,
                modifier = Modifier.fillMaxSize().hazeSource(hazeState),
                enterTransition = {
                    if (still) EnterTransition.None else fadeIn(tween(motion.ms(220))) + scaleIn(tween(motion.ms(260)), initialScale = 0.97f)
                },
                exitTransition = { if (still) ExitTransition.None else fadeOut(tween(motion.ms(160))) },
                popEnterTransition = { if (still) EnterTransition.None else fadeIn(tween(motion.ms(220))) },
                popExitTransition = {
                    if (still) ExitTransition.None else fadeOut(tween(motion.ms(160))) + scaleOut(tween(motion.ms(220)), targetScale = 0.97f)
                },
            ) {
                composable<HomeRoute> {
                    HomeScreen(
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenSettings = { nav.switchTab(MoreRoute) },
                        onOpenSource = { id, latest -> nav.navigate(SourceRoute(id, latest)) },
                        onOpenSourceSearch = { id, q -> nav.navigate(SourceRoute(id, query = q)) },
                        onOpenExtension = { nav.navigate(ExtensionRoute(it)) },
                        onOpenHikariDetails = { nav.navigate(HikariAddonRoute(it)) },
                        onOpenSoraDetails = { nav.navigate(SoraAddonRoute(it)) },
                        onOpenRepos = { nav.navigate(ReposRoute) },
                        onOpenModuleLibrary = { nav.navigate(ModuleLibraryRoute(it)) },
                    )
                }
                composable<SearchRoute> { back ->
                    val r = back.toRoute<SearchRoute>()
                    SearchScreen(
                        initialQuery = r.query,
                        forceSources = r.sources,
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenSource = { id, q -> nav.navigate(SourceRoute(id, query = q)) },
                        onOpenSources = { nav.navigate(SourcesRoute()) },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable<SearchTabRoute> {
                    SearchScreen(
                        initialQuery = null,
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenSource = { id, q -> nav.navigate(SourceRoute(id, query = q)) },
                        onOpenSources = { if (hasTab(AppTab.SOURCES)) nav.switchTab(SourcesTabRoute) else nav.navigate(SourcesRoute()) },
                    )
                }
                composable<SourcesTabRoute> {
                    BrowseScreen(
                        onOpenSource = { id, latest -> nav.navigate(SourceRoute(id, latest)) },
                        onOpenExtension = { nav.navigate(ExtensionRoute(it)) },
                        onOpenHikariDetails = { nav.navigate(HikariAddonRoute(it)) },
                        onOpenSoraDetails = { nav.navigate(SoraAddonRoute(it)) },
                        onOpenRepos = { nav.navigate(ReposRoute) },
                        onOpenSearch = { nav.navigate(SearchRoute(sources = true)) },
                        onOpenModuleLibrary = { nav.navigate(ModuleLibraryRoute(it)) },
                    )
                }
                composable<TabsRoute> { TabsEditorScreen(onBack = { nav.popBackStack() }) }
                composable<ThemeRoute> { back ->
                    ThemeEditorScreen(
                        onBack = { nav.popBackStack() },
                        onOpenTabs = { nav.navigate(TabsRoute) },
                        initialSection = back.toRoute<ThemeRoute>().section,
                    )
                }
                composable<ListsRoute> { ListsScreen(onBack = { nav.popBackStack() }) }
                composable<SourcesRoute> { back ->
                    BrowseScreen(
                        onOpenSource = { id, latest -> nav.navigate(SourceRoute(id, latest)) },
                        onOpenExtension = { nav.navigate(ExtensionRoute(it)) },
                        onOpenHikariDetails = { nav.navigate(HikariAddonRoute(it)) },
                        onOpenSoraDetails = { nav.navigate(SoraAddonRoute(it)) },
                        onOpenRepos = { nav.navigate(ReposRoute) },
                        onOpenSearch = { nav.navigate(SearchRoute(sources = true)) },
                        onOpenModuleLibrary = { nav.navigate(ModuleLibraryRoute(it)) },
                        onBack = { nav.popBackStack() },
                        initialTab = back.toRoute<SourcesRoute>().tab,
                    )
                }
                composable<FavoritesRoute> {
                    FavoritesScreen(
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenHome = { if (hasTab(AppTab.HOME)) nav.switchTab(HomeRoute) else nav.navigate(HomeRoute) },
                        onEditLists = { nav.navigate(ListsRoute) },
                    )
                }
                composable<HistoryRoute> {
                    HistoryScreen(onOpenAnime = { nav.navigate(DetailsRoute(it)) })
                }
                composable<UpdatesRoute> {
                    UpdatesScreen(
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenFavorites = { if (hasTab(AppTab.FAVORITES)) nav.switchTab(FavoritesRoute) else nav.navigate(FavoritesRoute) },
                        onBack = if (hasTab(AppTab.UPDATES)) null else ({ nav.popBackStack() }),
                    )
                }
                composable<ActivityRoute> {
                    ActivityScreen(
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenFavorites = { if (hasTab(AppTab.FAVORITES)) nav.switchTab(FavoritesRoute) else nav.navigate(FavoritesRoute) },
                    )
                }
                composable<ShortsRoute> {
                    ShortsScreen(shortsSession, onOpenAnime = { nav.navigate(DetailsRoute(it)) })
                }
                composable<MoreRoute> {
                    OtherScreen(
                        onOpenSettings = { nav.navigate(AppSettingsRoute) },
                        onOpenNetwork = { nav.navigate(NetworkRoute) },
                        onOpenStats = { nav.navigate(StatsRoute) },
                        onOpenAbout = { nav.navigate(AboutRoute) },
                    )
                }
                composable<AppSettingsRoute> {
                    SettingsPage(
                        nav = nav,
                        hasSourcesTab = hasTab(AppTab.SOURCES),
                        onBack = { nav.popBackStack() },
                    )
                }
                composable<SettingsCategoryRoute> { back ->
                    val route = back.toRoute<SettingsCategoryRoute>()
                    val category = SettingsCategory.entries.firstOrNull { it.name == route.category }
                    SettingsPage(
                        nav = nav,
                        hasSourcesTab = hasTab(AppTab.SOURCES),
                        category = category,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable<ModuleLibraryRoute> { back ->
                    ModuleLibraryScreen(back.toRoute<ModuleLibraryRoute>().url, onBack = { nav.popBackStack() })
                }
                composable<SourceRoute> { back ->
                    val r = back.toRoute<SourceRoute>()
                    SourceScreen(
                        sourceId = r.sourceId,
                        startLatest = r.latest,
                        initialQuery = r.query,
                        onBack = { nav.popBackStack() },
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onOpenPrefs = { nav.navigate(SourcePrefsRoute(r.sourceId)) },
                    )
                }
                composable<DetailsRoute> { back ->
                    DetailsScreen(
                        animeId = back.toRoute<DetailsRoute>().animeId,
                        onBack = { nav.popBackStack() },
                        onOpenAnime = { nav.navigate(DetailsRoute(it)) },
                        onSearch = { q -> nav.navigate(SearchRoute(q, sources = true)) },
                        onOpenSources = { nav.navigate(SourcesRoute()) },
                        onOpenStudio = { nav.navigate(ThemeRoute(section = "PAGE_HEADER")) },
                    )
                }
                composable<SourcePrefsRoute> { back ->
                    SourcePreferencesScreen(back.toRoute<SourcePrefsRoute>().sourceId, onBack = { nav.popBackStack() })
                }
                composable<ExtensionRoute> { back ->
                    ExtensionDetailsScreen(
                        pkgName = back.toRoute<ExtensionRoute>().pkgName,
                        onBack = { nav.popBackStack() },
                        onOpenSource = { nav.navigate(SourceRoute(it)) },
                        onOpenPrefs = { nav.navigate(SourcePrefsRoute(it)) },
                    )
                }
                composable<HikariAddonRoute> { back ->
                    HikariAddonDetailsScreen(
                        sourceId = back.toRoute<HikariAddonRoute>().sourceId,
                        onBack = { nav.popBackStack() },
                        onOpenSource = { nav.navigate(SourceRoute(it)) },
                        onOpenPrefs = { nav.navigate(SourcePrefsRoute(it)) },
                    )
                }
                composable<SoraAddonRoute> { back ->
                    SoraAddonDetailsScreen(
                        moduleId = back.toRoute<SoraAddonRoute>().moduleId,
                        onBack = { nav.popBackStack() },
                        onOpenSource = { nav.navigate(SourceRoute(it)) },
                    )
                }
                composable<ReposRoute> {
                    ReposScreen(
                        onBack = { nav.popBackStack() },
                        initialUrl = null,
                        onOpenLibrary = { nav.navigate(ModuleLibraryRoute(it)) },
                    )
                }
                composable<AboutRoute> { AboutScreen(onBack = { nav.popBackStack() }) }
                composable<JournalRoute> { JournalScreen(onBack = { nav.popBackStack() }) }
                composable<StatsRoute> { app.hikari.ui.stats.StatsScreen(onBack = { nav.popBackStack() }) }
                composable<NetworkRoute> { app.hikari.ui.settings.NetworkScreen(onBack = { nav.popBackStack() }) }
            }

            // «Тема → Эффект»: petals, snow, leaves or fireflies over the screens; every touch goes through them.
            SeasonEffects(settings.theme.effect, Modifier.fillMaxSize(), animate = !still)

            // A tab that was taken off the bar can stay under the others in the back stack (the start of the
            // graph): back leaves for the start tab, and from it — out of the app, as usual.
            val below = nav.previousBackStackEntry?.destination
            val belowIsTab = below != null && tabs.any { below.hasRoute(it.routeClass) }
            BackHandler(enabled = showBar && below != null && !belowIsTab) {
                val start = settings.effectiveStartTab
                if (tabs.getOrNull(currentTab)?.tab != start) nav.switchTab(start.toTab().route)
                else context.findActivity()?.moveTaskToBack(true)
            }

            AnimatedVisibility(
                visible = showBar,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = if (still) EnterTransition.None else slideInVertically(tween(motion.ms(260))) { it } + fadeIn(),
                exit = if (still) ExitTransition.None else slideOutVertically(tween(motion.ms(200))) { it } + fadeOut(),
            ) {
                BottomNavBar(
                    tabs = tabs,
                    selected = currentTab.coerceAtLeast(0),
                    hazeState = hazeState,
                    style = settings.navStyle,
                    labels = settings.navLabels,
                    onSelect = { index ->
                        val tab = tabs[index]
                        if (index == currentTab) return@BottomNavBar
                        nav.switchTab(tab.route)
                    },
                )
            }

            SnackbarHost(
                snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = if (showBar) snackbarLift(settings.navStyle) else 16.dp, start = 12.dp, end = 12.dp),
            ) { data ->
                Snackbar(
                    data,
                    shape = RoundedCornerShape(corner(16)),
                    containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    actionColor = MaterialTheme.colorScheme.inversePrimary,
                    dismissActionContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                )
            }
        }

        var crash by rememberSaveable { mutableStateOf(crashLog) }
        crash?.let { log -> CrashDialog(log) { crash = null } }

        when (val link = deepLink) {
            // «Добавить» adds the repository right in the dialog and shows its extensions (it used to only
            // open «Добавить по ссылке» — and the adding was cancelled as the dialog closed).
            is DeepLink.Repo -> ReposDeepLinkDialog(link.url, onDismiss = onDeepLinkConsumed, onAdded = { repo ->
                onDeepLinkConsumed()
                nav.navigate(SourcesRoute(tab = 1)) { launchSingleTop = true }
                scope.launch { snackbar.showSnackbar("Репозиторий «${repo.name}» добавлен — его расширения здесь, ставьте кнопкой «Установить»") }
            })
            is DeepLink.Module -> ModuleInstallDialog(
                url = link.url,
                onDismiss = onDeepLinkConsumed,
                onAdded = { m ->
                    onDeepLinkConsumed()
                    scope.launch { snackbar.showSnackbar("Модуль «${m.manifest.sourceName}» добавлен") }
                },
            )
            is DeepLink.Library -> LaunchedEffect(link) {
                // sora://default_page: the library becomes a list of modules in «Расширения»;
                // a page without a list is opened as a web page, as before.
                val loading = scope.launch { snackbar.showSnackbar("Загружаем каталог модулей…", duration = SnackbarDuration.Indefinite) }
                val repo = runCatching { app.hikari.container(context).soraRepos.add(link.url) }.getOrNull()
                loading.cancel()
                // Consumed last: this effect leaves the composition with the link.
                onDeepLinkConsumed()
                if (repo != null) {
                    nav.navigate(SourcesRoute(tab = 1))
                    scope.launch { snackbar.showSnackbar("Каталог «${repo.name}»: ${app.hikari.ui.browse.modulesCount(repo.modules.size)} — добавляйте кнопкой «Добавить»") }
                } else {
                    settingsRepo.setModuleLibraryUrl(link.url)
                    nav.navigate(ModuleLibraryRoute(link.url))
                }
            }
            DeepLink.Updates -> LaunchedEffect(link) {
                onDeepLinkConsumed()
                when {
                    hasTab(AppTab.ACTIVITY) -> {
                        ActivityPage.open(ActivityPage.NEW)
                        nav.switchTab(ActivityRoute)
                    }
                    hasTab(AppTab.UPDATES) -> nav.switchTab(UpdatesRoute)
                    else -> nav.navigate(UpdatesRoute) { launchSingleTop = true }
                }
            }
            is DeepLink.ShikimoriLogin -> LaunchedEffect(link) {
                onDeepLinkConsumed()
                // The app scope: this effect leaves the composition with the link.
                scope.launch {
                    val account = app.hikari.container(context).shikimoriAccount
                    val site = ShikimoriAccount.TITLE
                    val code = link.code
                    val message = if (code == null) {
                        "Вход в $site отменён" + (link.error?.let { ": $it" } ?: "")
                    } else {
                        runCatching { account.finishLogin(code, link.state) }.fold(
                            { "Вы вошли в $site как ${it.nickname} — досмотренные серии будут отмечаться в списке" },
                            { "Не удалось войти в $site: ${it.readableMessage()}" },
                        )
                    }
                    snackbar.showSnackbar(message)
                }
            }
            // A shared theme: a look at it first, then on (and, if asked, into «Мои темы»).
            is DeepLink.Theme -> {
                val theme = remember(link) { ThemeCodes.decode(link.link) }
                if (theme == null) {
                    LaunchedEffect(link) {
                        onDeepLinkConsumed()
                        scope.launch { snackbar.showSnackbar("Ссылка на тему повреждена — попросите прислать её ещё раз") }
                    }
                } else {
                    ThemeImportDialog(
                        theme = theme,
                        onApply = { save ->
                            onDeepLinkConsumed()
                            settingsRepo.setTheme(theme)
                            if (save) settingsRepo.saveLook(theme.name, withLayout = false, theme = theme)
                            val saved = if (save) " и сохранена в «Мои темы»" else ""
                            scope.launch { snackbar.showSnackbar("Тема «${theme.name}» включена$saved") }
                        },
                        onDismiss = onDeepLinkConsumed,
                    )
                }
            }
            is DeepLink.Open -> LaunchedEffect(link) {
                onDeepLinkConsumed()
                when (link.screen) {
                    DeepLink.SCREEN_SEARCH -> if (hasTab(AppTab.SEARCH)) nav.switchTab(SearchTabRoute) else nav.navigate(SearchRoute(sources = true))
                    DeepLink.SCREEN_LIBRARY -> if (hasTab(AppTab.FAVORITES)) nav.switchTab(FavoritesRoute) else nav.navigate(FavoritesRoute)
                    DeepLink.SCREEN_HISTORY -> when {
                        hasTab(AppTab.HISTORY) -> nav.switchTab(HistoryRoute)
                        hasTab(AppTab.ACTIVITY) -> {
                            app.hikari.ui.activity.ActivityPage.open(app.hikari.ui.activity.ActivityPage.HISTORY)
                            nav.switchTab(ActivityRoute)
                        }
                        else -> nav.navigate(HistoryRoute)
                    }
                    DeepLink.SCREEN_STATS -> nav.navigate(StatsRoute)
                    else -> Unit
                }
            }
            is DeepLink.Anime -> LaunchedEffect(link) {
                onDeepLinkConsumed()
                nav.navigate(DetailsRoute(link.id))
            }
            is DeepLink.Continue -> {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                LaunchedEffect(link) {
                    onDeepLinkConsumed()
                    // The effect leaves the composition with the link: the rest runs in the screen's scope.
                    scope.launch {
                        val pick = pickContinue(ctx, link.id)
                        val title = pick.title
                        val episode = pick.episode
                        when {
                            title == null -> {
                                val id = link.id
                                if (id != null) nav.navigate(DetailsRoute(id)) else snackbar.showSnackbar("Продолжать пока нечего — история пуста")
                            }
                            episode == null -> {
                                nav.navigate(DetailsRoute(title.ownerId))
                                snackbar.showSnackbar("«${title.title}»: все серии просмотрены")
                            }
                            else -> ctx.startActivity(app.hikari.ui.player.PlayerActivity.intent(ctx, episode.animeId, episode.id))
                        }
                        Unit
                    }
                }
            }
            null -> Unit
        }
    }
}

/** [Motion.FAST]: the same animation in half the time. */
private fun Motion.ms(normal: Int): Int = if (this == Motion.FAST) normal / 2 else normal

@Composable
private fun SettingsPage(
    nav: NavHostController,
    hasSourcesTab: Boolean,
    category: SettingsCategory? = null,
    onBack: (() -> Unit)? = null,
) {
    SettingsScreen(
        category = category,
        onBack = onBack,
        onOpenCategory = { section -> nav.navigate(SettingsCategoryRoute(section.name)) },
        onOpenSources = { if (hasSourcesTab) nav.switchTab(SourcesTabRoute) else nav.navigate(SourcesRoute()) },
        onOpenTabs = { nav.navigate(TabsRoute) },
        onOpenTheme = { nav.navigate(ThemeRoute()) },
        onOpenRepos = { nav.navigate(ReposRoute) },
        onOpenAbout = { nav.navigate(AboutRoute) },
        onOpenJournal = { nav.navigate(JournalRoute) },
        onOpenStats = { nav.navigate(StatsRoute) },
        onOpenNetwork = { nav.navigate(NetworkRoute) },
        onOpenModuleLibrary = { nav.navigate(ModuleLibraryRoute(it)) },
    )
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun NavHostController.switchTab(route: Any) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun CrashDialog(log: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Приложение было закрыто из-за ошибки") },
        text = {
            Column(Modifier.height(260.dp).verticalScroll(rememberScrollState())) {
                Text(log, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log)
                context.startActivity(Intent.createChooser(send, "Отправить лог"))
                onDismiss()
            }) { Text("Поделиться логом") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun ReposDeepLinkDialog(url: String, onDismiss: () -> Unit, onAdded: (app.hikari.data.db.RepoEntity) -> Unit) {
    val context = LocalContext.current
    val ext = app.hikari.container(context).extensions
    // The dialog stays open until the repository is added, so its scope outlives the request.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var busy by remember(url) { mutableStateOf(false) }
    var error by remember(url) { mutableStateOf<String?>(null) }
    val known = ext.repos.collectAsStateWithLifecycle().value.any { r ->
        r.baseUrl == (app.hikari.extension.RepoApi.normalize(url) ?: url)
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (known) "Обновить репозиторий?" else "Добавить репозиторий?") },
        text = {
            Column {
                Text("Репозиторий расширений:")
                Spacer(Modifier.height(4.dp))
                Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (known) {
                    Spacer(Modifier.height(8.dp))
                    Text("Он уже добавлен — список расширений будет загружен заново.", style = MaterialTheme.typography.bodySmall)
                }
                if (busy) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Загружаем список расширений…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Добавляйте только источники, которым доверяете.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        onAdded(ext.addRepo(url))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        error = e.readableMessage()
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (error != null) "Повторить" else if (known) "Обновить" else "Добавить") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Отмена") } },
    )
}
