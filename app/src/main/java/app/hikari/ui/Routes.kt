package app.hikari.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute

/** [sources] — search the user's sources instead of the Shikimori catalogue (opened from an anime page). */
@Serializable data class SearchRoute(val query: String? = null, val sources: Boolean = false)

@Serializable data object FavoritesRoute
@Serializable data object HistoryRoute

/** «Уведомления»: new episodes of the favourites by days. */
@Serializable data object UpdatesRoute
@Serializable data object ActivityRoute
@Serializable data object ShortsRoute
@Serializable data object MoreRoute
@Serializable data object AppSettingsRoute
@Serializable data class SettingsCategoryRoute(val category: String)

/** «Поиск» and «Источники» as tabs of the bottom bar (no back button). */
@Serializable data object SearchTabRoute
@Serializable data object SourcesTabRoute

/** The editor of the bottom bar. */
@Serializable data object TabsRoute

/** «Другое → Оформление»: the theme studio. */
@Serializable data class ThemeRoute(val section: String? = null)


@Serializable data object ListsRoute

/** «Источники» opened from the settings or a hint (also a page of «Главная»): same screen with a back button. */
@Serializable data class SourcesRoute(val tab: Int = 0)

/** A Sora module library page (sora://default_page). */
@Serializable data class ModuleLibraryRoute(val url: String)
@Serializable data class SourceRoute(val sourceId: Long, val latest: Boolean = false, val query: String? = null)
@Serializable data class DetailsRoute(val animeId: Long)
@Serializable data class SourcePrefsRoute(val sourceId: Long)
@Serializable data class ExtensionRoute(val pkgName: String)
@Serializable data class HikariAddonRoute(val sourceId: Long)
@Serializable data class SoraAddonRoute(val moduleId: Long)
@Serializable data object ReposRoute
@Serializable data object AboutRoute
@Serializable data object JournalRoute
@Serializable data object StatsRoute
@Serializable data object NetworkRoute

/** Extra bottom padding for screens drawn below the navigation bar. */
val LocalBottomBarPadding = compositionLocalOf { 0.dp }
val LocalSnackbar = compositionLocalOf { SnackbarHostState() }

val NavBarHeight: Dp = 64.dp

/** The gap under the floating bar. */
val NavBarMargin: Dp = 10.dp
