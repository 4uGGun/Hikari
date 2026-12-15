package app.hikari.ui.details

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.palette.graphics.Palette
import app.hikari.container
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.genreList
import app.hikari.data.safeTitle
import app.hikari.ui.LocalSnackbar
import app.hikari.ui.components.CoverImage
import app.hikari.ui.components.CardSurface
import app.hikari.ui.components.DrawableIcon
import app.hikari.ui.components.SoftButton
import app.hikari.ui.components.Tag
import app.hikari.ui.components.EmptyState
import app.hikari.ui.components.ErrorState
import app.hikari.ui.components.GlassIconButton
import app.hikari.ui.components.PrimaryButton
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.components.InfoChip
import app.hikari.ui.components.PosterCard
import app.hikari.ui.components.shimmer
import app.hikari.ui.launchCatching
import app.hikari.ui.player.PlayerActivity
import app.hikari.ui.theme.AccentOverride
import androidx.compose.foundation.layout.widthIn
import app.hikari.data.MyScorePlace
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import app.hikari.data.PlayPlace
import androidx.compose.material.icons.rounded.Tune
import app.hikari.data.StudioPlace
import app.hikari.data.ActionsPlace
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyListScope
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.theme.HikariLook
import app.hikari.ui.settings.paletteColors
import app.hikari.ui.settings.PageCustomizeSheet
import app.hikari.data.ThemeGenerator
import app.hikari.data.DetailsOrder
import app.hikari.data.DetailsLook
import app.hikari.data.CoverTint
import app.hikari.data.AppTheme
import app.hikari.data.AppSettings
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import app.hikari.ui.webview.WebViewActivity
import app.hikari.util.episodeNumberText
import app.hikari.util.numberedEpisodeName
import app.hikari.util.episodesCount
import app.hikari.util.formatTime
import app.hikari.util.plural
import app.hikari.util.shortDate
import app.hikari.util.statusName
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.hikari.ui.favorites.ListPickerDialog
import app.hikari.ui.favorites.rememberCatalogListPicker
import app.hikari.ui.theme.shelfWidth
import app.hikari.catalog.formatScore
import app.hikari.data.RatingSource

@Composable
fun DetailsScreen(
    animeId: Long,
    onBack: () -> Unit,
    onOpenAnime: (Long) -> Unit,
    onSearch: (String) -> Unit,
    onOpenSources: () -> Unit = {},
    /** «Тема и раскладка» on the page «Шапка». */
    onOpenStudio: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: DetailsViewModel = viewModel { DetailsViewModel(context.container, animeId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by context.container.settings.state.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val askList by vm.askList.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val currentList by vm.currentList.collectAsStateWithLifecycle()
    val shikimoriUser by context.container.shikimoriAccount.user.collectAsStateWithLifecycle()
    val chooseCatalogList = rememberCatalogListPicker(context.container.library, context.container.listSync, shikimoriUser != null)
    val rate by vm.rate.collectAsStateWithLifecycle()
    val related by vm.related.collectAsStateWithLifecycle()
    val similar by vm.similar.collectAsStateWithLifecycle()
    LaunchedEffect(shikimoriUser?.id, currentList) { vm.loadRate() }
    var scoreOpen by rememberSaveable { mutableStateOf(false) }
    val shownRate = rate
    if (scoreOpen && shownRate != null) {
        ScoreSheet(
            rate = shownRate,
            listName = lists.firstOrNull { it.id == currentList }?.name,
            onPick = { vm.setScore(it) },
            onChangeList = {
                scoreOpen = false
                vm.toggleFavorite()
            },
            onDismiss = { scoreOpen = false },
        )
    }
    if (askList) {
        val favorite = state.anime?.favorite == true
        ListPickerDialog(
            title = if (favorite) "Переложить в список" else "Куда добавить?",
            categories = lists,
            current = currentList,
            synced = shikimoriUser != null,
            onPick = { vm.putInList(it) },
            onCreate = { vm.createList(it) },
            onDismiss = { vm.dismissList() },
            onRemove = if (favorite) ({ vm.removeFavorite() }) else null,
        )
    }
    LaunchedEffect(Unit) {
        vm.play.collect { (anime, episode) -> context.startActivity(PlayerActivity.intent(context, anime, episode)) }
    }
    val auto by vm.autoFinderState.collectAsStateWithLifecycle()
    val manual by vm.manualFinderState.collectAsStateWithLifecycle()
    var picker by rememberSaveable(animeId) { mutableStateOf(false) }
    var watchQuery by rememberSaveable(animeId) { mutableStateOf<String?>(null) }
    var manualVisible by rememberSaveable(animeId) { mutableStateOf(true) }
    var watchVoice by rememberSaveable(animeId) { mutableStateOf<String?>(null) }
    var watchQuality by rememberSaveable(animeId) { mutableStateOf<Int?>(null) }
    var sortingOpen by rememberSaveable(animeId) { mutableStateOf(false) }
    val sourceScroll = rememberLazyListState()
    val allMetadata by vm.watchMetadata.collectAsStateWithLifecycle()
    val watchMetadata = remember(state.options, allMetadata) {
        state.options.mapNotNull { option ->
            allMetadata[option.entryId]?.let { option.entryId to it }
        }.toMap()
    }
    val displayOptions = remember(state.options, watchMetadata, watchVoice, watchQuality) {
        sortedWatchOptions(state.options, watchMetadata, watchVoice, watchQuality)
    }
    val metadataLoading by vm.watchMetadataLoading.collectAsStateWithLifecycle()
    val progress by vm.watchMetadataProgress.collectAsStateWithLifecycle()
    val catalogVoices by vm.catalogVoices.collectAsStateWithLifecycle()
    val voicesLoading by vm.catalogVoicesLoading.collectAsStateWithLifecycle()
    // A requested dub can require looking past the first sampled episode. Late sources join in place.
    // When the filter is cleared from the page, also stop the old search with the sheet closed.
    if ((picker && sortingOpen) || watchVoice != null || watchQuality != null || progress.voice != null) {
        LaunchedEffect(state.options, watchVoice, state.catalog?.id) {
            vm.loadWatchMetadata(state.options, voice = watchVoice)
        }
    }
    val awaitingVoice = progress.awaitingVoice(watchVoice)
    val watchOrder = WatchOrderUi(
        voice = watchVoice,
        quality = watchQuality,
        voices = remember(catalogVoices, watchMetadata) { watchVoices(catalogVoices, watchMetadata) },
        metadata = watchMetadata,
        loading = metadataLoading || awaitingVoice ||
            (watchVoice == null && (!auto.started || auto.running || progress.completed < progress.total)),
        catalogLoading = voicesLoading,
        progress = if (awaitingVoice) WatchMetaProgress(total = progress.total, voice = watchVoice) else progress,
        expanded = sortingOpen,
        onExpand = { sortingOpen = it },
        onChange = { voice, quality ->
            watchVoice = voice
            watchQuality = quality
            // Show the new leaders, but never interrupt a swipe as late metadata arrives.
            sourceScroll.requestScrollToItem(0)
        },
        onRetry = {
            if (auto.sources.any { it.error != null }) vm.findSources(force = true)
            vm.loadWatchMetadata(state.options, retry = true, voice = watchVoice)
        },
    )
    val filterStatus = watchOrder.filterStatus(auto, displayOptions)
    // The episode of «Все» whose source is being chosen, by number — so the sheet stays live.
    var choosingFor by rememberSaveable { mutableStateOf<Float?>(null) }
    var coverBitmap by remember { mutableStateOf<Bitmap?>(null) }
    // «Настроить страницу»: the sheet changes the page behind it at once, the settings get it too.
    var customizing by rememberSaveable { mutableStateOf(false) }
    var editedLook by remember { mutableStateOf<DetailsLook?>(null) }
    val pageLook = editedLook ?: settings.details
    val look = pageLook
    LaunchedEffect(coverBitmap, look.cover) {
        val bmp = coverBitmap ?: return@LaunchedEffect
        if (look.cover == CoverTint.OFF) return@LaunchedEffect
        val colors = withContext(Dispatchers.Default) { paletteAccent(bmp) } ?: return@LaunchedEffect
        vm.setAccent(colors.first, colors.second)
    }
    // «Вся страница»: a theme made of the cover colours, with the user's shapes, font and effects.
    var coverColors by remember { mutableStateOf<List<Int>?>(null) }
    LaunchedEffect(coverBitmap, look.cover) {
        val bmp = coverBitmap ?: return@LaunchedEffect
        if (look.cover != CoverTint.FULL || coverColors != null) return@LaunchedEffect
        coverColors = withContext(Dispatchers.Default) { runCatching { paletteColors(bmp) }.getOrNull() }
    }
    val coverTheme = remember(coverColors, settings.theme, look.cover) {
        coverColors?.takeIf { look.cover == CoverTint.FULL }?.let { ThemeGenerator.fromColors(it, settings.theme.name, settings.theme) }
    }
    val accent = state.accent.takeIf { look.cover == CoverTint.ACCENT }
    CoverColors(coverTheme, settings, accent?.first) {
        DetailsContent(
            state = state,
            onBack = onBack,
            onRefresh = { vm.refresh() },
            onFavorite = { vm.toggleFavorite() },
            rate = rate,
            onRate = { scoreOpen = true },
            onPlay = { ep -> context.startActivity(PlayerActivity.intent(context, ep.animeId, ep.id)) },
            onSeen = { ep, seen -> vm.setSeen(ep, seen) },
            onPreviousSeen = { vm.markPreviousSeen(it) },
            onMarkAll = { vm.markAll(it) },
            onSort = { vm.toggleSort() },
            onSeason = { season ->
                if (state.isCatalog) vm.linkSeason(season)
                else scope.launchCatching(snackbar) { onOpenAnime(vm.openSeason(season)) }
            },
            onWebView = {
                scope.launchCatching(snackbar) {
                    val url = vm.webUrl() ?: error("Источник не поддерживает WebView")
                    context.startActivity(WebViewActivity.intent(context, url, state.anime?.source, state.anime?.title))
                }
            },
            onShare = {
                scope.launchCatching(snackbar) {
                    val url = vm.webUrl() ?: error("Нет ссылки")
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "${state.anime?.title}\n$url")
                    context.startActivity(Intent.createChooser(send, "Поделиться"))
                }
            },
            onSearch = { state.anime?.title?.let(onSearch) },
            onCoverBitmap = { if (coverBitmap == null) coverBitmap = it },
            onOpenSourcePage = {
                scope.launchCatching(snackbar) {
                    val url = vm.sourceUrl() ?: error("Источник не поддерживает WebView")
                    context.startActivity(WebViewActivity.intent(context, url, state.linked?.source, state.linked?.title))
                }
            },
            onOpenPicker = { picker = true },
            displayOptions = displayOptions,
            sourceScroll = sourceScroll,
            voiceStatus = if (filterStatus == null) null else {
                { VoiceFilterNotice(filterStatus, watchOrder.onRetry, onClear = { watchOrder.onChange(null, watchQuality) }) }
            },
            onOpenSources = onOpenSources,
            look = pageLook,
            onCustomize = { customizing = true },
            onPlayPlace = { place ->
                val next = pageLook.copy(playPlace = place)
                editedLook = next.takeIf { customizing }
                context.container.settings.setDetailsLook(next)
            },
            onOpenOptionPage = { option ->
                scope.launchCatching(snackbar) {
                    val url = vm.sourceUrlOf(option.entryId) ?: error("Источник не поддерживает WebView")
                    context.startActivity(WebViewActivity.intent(context, url, option.sourceId, option.name))
                }
            },
            onSelectOption = { vm.selectOption(it.entryId) },
            onShowAll = { vm.showAll() },
            related = related,
            similar = similar,
            onOpenRelated = { vm.openRelated(it, onOpenAnime) },
            onChooseCatalogList = chooseCatalogList,
            onMergedClick = { ep ->
                val only = ep.variants.singleOrNull()
                if (only != null) vm.play(only) else choosingFor = ep.number
            },
            onContinueMerged = { ep ->
                val preferred = ep.preferredVariant(state.linked?.id)
                if (preferred != null) vm.play(preferred) else choosingFor = ep.number
            },
            onSeenMerged = { ep, seen -> vm.setSeen(ep, seen) },
            onPreviousSeenMerged = { vm.markPreviousSeen(it) },
        )
    }
    if (customizing) {
        PageCustomizeSheet(
            settings = settings,
            look = pageLook,
            onChange = {
                editedLook = it
                context.container.settings.setDetailsLook(it)
            },
            onOpenStudio = {
                customizing = false
                onOpenStudio()
            },
            onDismiss = {
                customizing = false
                editedLook = null
            },
        )
    }
    if (picker) {
        val title = state.catalog?.title ?: state.anime?.title.orEmpty()
        LaunchedEffect(state.anime?.id) { if (state.isCatalog) vm.loadCatalogVoices() }
        SourcePickerSheet(
            title = title,
            auto = auto,
            manual = manual,
            options = displayOptions,
            search = WatchSearchUi(
                query = watchQuery ?: manual.manualQuery ?: title,
                manualVisible = manualVisible,
                onChange = { text, visible ->
                    watchQuery = text
                    manualVisible = visible
                },
            ),
            order = watchOrder,
            selected = state.linked?.id,
            showAll = state.showAll,
            onSelect = {
                picker = false
                vm.selectOption(it.entryId)
            },
            onShowAll = {
                picker = false
                vm.showAll()
            },
            onPick = { source, anime ->
                picker = false
                manualVisible = false
                vm.link(source.sourceId, anime, playAfter = false)
            },
            onRetry = { vm.findSources(force = true) },
            onManualSearch = { q -> vm.findSourcesManual(q) },
            onOpenSources = {
                picker = false
                onOpenSources()
            },
            onDismiss = { picker = false },
        )
    }
    val choosing = choosingFor?.takeIf { filterStatus == null }?.let { n -> state.merged.firstOrNull { it.number == n } }
    if (choosing != null) {
        EpisodeSourceSheet(
            episode = choosing,
            preferred = choosing.preferredVariant(state.linked?.id),
            onPick = {
                choosingFor = null
                vm.play(it)
            },
            onDismiss = { choosingFor = null },
        )
    }
}

/**
 * The page in the colours of its cover: a whole theme made of them ([theme], «Вся страница»), only the accent
 * ([accent], «Только акцент») or the colours of the app.
 */
@Composable
private fun CoverColors(theme: AppTheme?, settings: AppSettings, accent: Color?, content: @Composable () -> Unit) {
    when {
        // The density is already scaled by the theme of the app: the page keeps it.
        theme != null -> HikariTheme(settings.copy(theme = theme), scaleUi = false, content = content)
        else -> AccentOverride(accent, content)
    }
}

private fun paletteAccent(bitmap: Bitmap): Pair<Color, Color>? {
    val palette = Palette.from(bitmap).maximumColorCount(24).generate()
    val main = (palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.dominantSwatch)?.rgb ?: return null
    val second = (palette.darkVibrantSwatch ?: palette.mutedSwatch ?: palette.lightMutedSwatch)?.rgb ?: main
    fun tune(c: Color): Color {
        val l = c.luminance()
        return when {
            l < 0.12f -> lerp(c, Color.White, 0.35f)
            l > 0.75f -> lerp(c, Color.Black, 0.25f)
            else -> c
        }
    }
    return tune(Color(main)) to tune(Color(second))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsContent(
    state: DetailsState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onFavorite: () -> Unit,
    onPlay: (EpisodeEntity) -> Unit,
    onSeen: (EpisodeEntity, Boolean) -> Unit,
    onPreviousSeen: (EpisodeEntity) -> Unit,
    onMarkAll: (Boolean) -> Unit,
    onSort: () -> Unit,
    onSeason: (SAnime) -> Unit,
    onWebView: () -> Unit,
    onShare: () -> Unit,
    onSearch: () -> Unit,
    onCoverBitmap: (Bitmap) -> Unit,
    onOpenSourcePage: () -> Unit = {},
    /** «Где смотреть»: every source with its search status, plus a manual search. */
    onOpenPicker: () -> Unit = {},
    /** No sources yet: the sources screen. */
    onOpenSources: () -> Unit = {},
    onSelectOption: (SourceOption) -> Unit = {},
    onShowAll: () -> Unit = {},
    /** An episode of «Все»: plays it, asking which source when several have it. */
    onMergedClick: (MergedEpisode) -> Unit = {},
    /** The big button on «Все»: continues in the source of the last watch without asking. */
    onContinueMerged: (MergedEpisode) -> Unit = {},
    onSeenMerged: (MergedEpisode, Boolean) -> Unit = { _, _ -> },
    onPreviousSeenMerged: (MergedEpisode) -> Unit = {},
    /** The own score on Shikimori.rip; null — no chip. */
    rate: RateState? = null,
    onRate: () -> Unit = {},
    /** «Страница аниме» of the theme studio. */
    look: DetailsLook = HikariLook.details,
    /** The «Настроить страницу» button in the corner; null — none. */
    onCustomize: (() -> Unit)? = null,
    /** A long press on a source of «Где смотреть»: its page in WebView. */
    onOpenOptionPage: (SourceOption) -> Unit = {},
    /** The floating «Смотреть» was dragged to another place. */
    onPlayPlace: (PlayPlace) -> Unit = {},
    /** «Связанные»: the franchise in watching order. */
    related: List<RelatedTitle> = emptyList(),
    /** «Похожие»: titles like this one; opened like those of «Связанные». */
    similar: List<RelatedTitle> = emptyList(),
    onOpenRelated: (RelatedTitle) -> Unit = {},
    onChooseCatalogList: ((app.hikari.catalog.CatalogAnime) -> Unit)? = null,
    displayOptions: List<SourceOption> = state.options,
    sourceScroll: LazyListState = rememberLazyListState(),
    voiceStatus: (@Composable () -> Unit)? = null,
) {
    val anime = state.anime
    val needsSource = needsWatchSource(state.isCatalog && voiceStatus != null, state.showAll, state.linked?.id, displayOptions)
    val action = mainAction(state, chooseSource = needsSource)
    fun runAction(action: MainAction) {
        when (action.kind) {
            MainAction.Kind.PLAY -> state.target?.let(onPlay)
            MainAction.Kind.PLAY_MERGED -> state.mergedTarget?.let(onContinueMerged)
            MainAction.Kind.PICKER -> onOpenPicker()
            MainAction.Kind.SOURCES -> onOpenSources()
            MainAction.Kind.NONE -> Unit
        }
    }
    val list = rememberLazyListState()
    // The big «Смотреть» scrolled away above: it floats at the bottom until it is back in sight.
    val buttonGone by remember {
        derivedStateOf {
            val info = list.layoutInfo.visibleItemsInfo
            info.isNotEmpty() && info.none { it.key == "actions" } && list.firstVisibleItemIndex > 0
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PullToRefreshBox(isRefreshing = state.refreshing && anime?.initialized == true, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = if (look.floatingPlay) 96.dp else 32.dp)) {
                item(key = "header") { Header(state, look, onCoverBitmap) }
                if (anime == null) return@LazyColumn
                item(key = "actions") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PrimaryButton(
                            text = action.text,
                            onClick = { runAction(action) },
                            icon = action.icon,
                            enabled = action.kind != MainAction.Kind.NONE,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(10.dp))
                        // «В звёздочке»: the star carries the own score; a tap opens the score and the list.
                        val scoreInStar = rate != null && look.myScore == MyScorePlace.STAR
                        StarButton(
                            favorite = anime.favorite,
                            score = rate?.score?.takeIf { scoreInStar && it > 0 },
                            onClick = if (scoreInStar) onRate else onFavorite,
                        )
                    }
                }
                if (rate != null && look.myScore == MyScorePlace.ROW) {
                    item(key = "rate") {
                        ScoreChip(rate, onRate, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                }
                fun LazyListScope.info() = item(key = "meta") {
                    Column(Modifier.padding(horizontal = 16.dp).animateContentSize()) {
                        if (look.order == DetailsOrder.EPISODES_FIRST) {
                            Text("О тайтле", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
                        }
                        val external = state.external
                        val genres = (external?.genres?.takeIf { it.isNotEmpty() } ?: anime.genreList()).takeIf { look.genres }.orEmpty()
                        if (genres.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                                genres.take(14).forEach { InfoChip(it) }
                            }
                        }
                        val description = (external?.description ?: anime.description)?.trim().orEmpty()
                        if (description.isEmpty() && state.isCatalog && state.catalog == null && state.refreshing) {
                            // The description is on its way from Shikimori: lines in its place, not an empty gap.
                            Spacer(Modifier.height(14.dp))
                            DescriptionSkeleton()
                        }
                        if (description.isNotEmpty()) {
                            var expanded by remember { mutableStateOf(false) }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (expanded || look.descriptionLines == 0) Int.MAX_VALUE else look.descriptionLines,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { expanded = !expanded },
                            )
                            if (!expanded && look.descriptionLines != 0 && description.length > look.descriptionLines * 45) {
                                Text(
                                    "Читать полностью",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Hikari.colors.accent,
                                    modifier = Modifier.padding(top = 4.dp).clickable { expanded = true },
                                )
                            }
                        }
                        if (external != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Описание и жанры — " + external.source.title + " (на английском)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        state.scores?.summary()?.takeIf { look.scores }?.let { line ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Оценки: " + line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val people = studioLine(state).takeIf { look.studio == StudioPlace.IN_DESCRIPTION }
                        if (people != null) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                people,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (look.actions == ActionsPlace.IN_PAGE) Spacer(Modifier.height(12.dp))
                        if (look.actions == ActionsPlace.IN_PAGE) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassIconButton(
                                Icons.Rounded.Language,
                                if (state.isCatalog) "Открыть на Shikimori" else "Открыть в WebView",
                                onWebView,
                                size = 40.dp,
                            )
                            GlassIconButton(Icons.Rounded.Share, "Поделиться", onShare, size = 40.dp)
                            if (state.isCatalog) {
                                GlassIconButton(Icons.Rounded.TravelExplore, "Где смотреть", onOpenPicker, size = 40.dp)
                            } else {
                                GlassIconButton(Icons.Rounded.Search, "Искать в других источниках", onSearch, size = 40.dp)
                            }
                        }
                    }
                }
                fun LazyListScope.relatedPart() {
                    if (look.related && related.size > 1) item(key = "related") { RelatedRow(related, look.relatedCards, onOpenRelated, onChooseCatalogList) }
                    if (look.similar && similar.isNotEmpty()) item(key = "similar") {
                        SimilarRow(similar, look.relatedCards, onOpenRelated, onChooseCatalogList)
                    }
                }
                if (look.order == DetailsOrder.INFO_FIRST) {
                    info()
                    relatedPart()
                }
                fun LazyListScope.episodesPart() {
                    if (state.isCatalog) {
                        item(key = "source") {
                            WhereToWatch(
                                state = state,
                                onSelect = onSelectOption,
                                onShowAll = onShowAll,
                                onOpenPicker = onOpenPicker,
                                onOpenPage = onOpenSourcePage,
                                onOpenOption = onOpenOptionPage,
                                options = displayOptions,
                                sourceScroll = sourceScroll,
                                voiceStatus = voiceStatus,
                                onOpenSources = onOpenSources,
                                onRetry = onRefresh,
                            )
                        }
                    }
                    if (needsSource) return
                    if (state.isCatalog && state.showAll) {
                        item(key = "episodesHeader") {
                            EpisodesHeader(state, onSort, onMarkAll)
                        }
                        if (state.merged.isEmpty()) {
                            if (state.options.any { it.loading }) {
                                items(6) {
                                    Box(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(corner(18))).shimmer())
                                }
                            } else {
                                item(key = "noEpisodes") {
                                    EmptyState(Icons.Rounded.VideoLibrary, "Серий пока нет", "Выберите источник выше — в некоторых тайтл разбит на сезоны.")
                                }
                            }
                        }
                        if (state.merged.isNotEmpty() && !state.guideReady) {
                            episodeSkeleton(state.merged.size)
                            return
                        }
                        episodeItems(
                            look,
                            state.merged,
                            key = { it.key },
                            episode = { it.episode.shown(state.frames, state.titles, look.episodeNames) },
                            isTarget = { it.number == state.mergedTarget?.number },
                            onClick = { onMergedClick(it) },
                            onSeen = { m, seen -> onSeenMerged(m, seen) },
                        ) { m ->
                            EpisodeRow(
                                m.episode.shown(state.frames, state.titles, look.episodeNames),
                                isTarget = m.number == state.mergedTarget?.number,
                                onClick = { onMergedClick(m) },
                                onSeen = { onSeenMerged(m, it) },
                                onPreviousSeen = { onPreviousSeenMerged(m) },
                                sources = m.variants.map { it.option },
                            )
                        }
                        return
                    }
                    if (state.isCatalog && state.linked == null && state.search.running && state.search.hasSources) {
                        items(5) {
                            Box(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(corner(18))).shimmer())
                        }
                    }
                    val owner = state.episodesOwner ?: return
                    if (state.error != null && state.episodes.isEmpty() && state.seasons.isEmpty()) {
                        item(key = "error") {
                            if (state.isCatalog) {
                                ErrorState(state.error, onRetry = onRefresh, secondaryLabel = "Другой источник", onSecondary = onOpenPicker)
                            } else {
                                ErrorState(state.error, onRetry = onRefresh, secondaryLabel = "Открыть в WebView", onSecondary = onWebView)
                            }
                        }
                    }
                    if (owner.fetchType == app.hikari.data.db.AnimeEntity.FETCH_SEASONS) {
                        item(key = "seasons") {
                            Column {
                                Text(
                                    if (state.isCatalog) "Сезоны в источнике" else "Сезоны",
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 10.dp),
                                )
                                if (state.seasons.isEmpty() && state.refreshing) {
                                    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(160.dp).clip(RoundedCornerShape(corner(18))).shimmer())
                                }
                                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(state.seasons) { season ->
                                        PosterCard(
                                            title = season.safeTitle().orEmpty(),
                                            cover = season.thumbnail_url,
                                            sourceId = owner.source,
                                            onClick = { onSeason(season) },
                                            modifier = Modifier.width(shelfWidth(120)),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        item(key = "episodesHeader") {
                            EpisodesHeader(state, onSort, onMarkAll)
                        }
                        if (state.episodes.isEmpty() && state.refreshing) {
                            items(6) {
                                Box(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(corner(18))).shimmer())
                            }
                        } else if (state.episodes.isEmpty() && state.error == null) {
                            item(key = "noEpisodes") {
                                EmptyState(Icons.Rounded.VideoLibrary, "Серий пока нет", "Потяните вниз, чтобы обновить.")
                            }
                        }
                        if (state.episodes.isNotEmpty() && !state.guideReady) {
                            episodeSkeleton(state.episodes.size)
                            return
                        }
                        episodeItems(
                            look,
                            state.episodes,
                            key = { it.id },
                            episode = { it.shown(state.frames, state.titles, look.episodeNames) },
                            isTarget = { it.id == state.target?.id },
                            onClick = { onPlay(it) },
                            onSeen = { ep, seen -> onSeen(ep, seen) },
                        ) { ep ->
                            EpisodeRow(
                                ep.shown(state.frames, state.titles, look.episodeNames),
                                isTarget = ep.id == state.target?.id,
                                onClick = { onPlay(ep) },
                                onSeen = { onSeen(ep, it) },
                                onPreviousSeen = { onPreviousSeen(ep) },
                            )
                        }
                    }
                }
                episodesPart()
                if (look.order == DetailsOrder.EPISODES_FIRST) {
                    info()
                    relatedPart()
                }
            }
        }
        if (anime != null && look.floatingPlay) {
            AnimatedVisibility(
                visible = buttonGone && action.kind != MainAction.Kind.NONE,
                enter = slideInVertically { it * 2 } + fadeIn(),
                exit = slideOutVertically { it * 2 } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
            ) {
                FloatingPlay(action.text, action.icon, look.playPlace, onPlayPlace, onClick = { runAction(action) })
            }
        }
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onBack, tint = Color.White, size = 42.dp)
            Spacer(Modifier.weight(1f))
            if (onCustomize != null) {
                GlassIconButton(Icons.Rounded.Tune, "Настроить страницу", onCustomize, tint = Color.White, size = 42.dp)
            }
            if (anime != null && look.actions == ActionsPlace.TOP) {
                Spacer(Modifier.width(8.dp))
                Box {
                    var menu by remember { mutableStateOf(false) }
                    GlassIconButton(Icons.Rounded.MoreVert, "Ещё", { menu = true }, tint = Color.White, size = 42.dp)
                    DropdownMenu(menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(corner(16))) {
                        DropdownMenuItem(
                            text = { Text(if (state.isCatalog) "Открыть на Shikimori" else "Открыть в WebView") },
                            leadingIcon = { Icon(Icons.Rounded.Language, null) },
                            onClick = { menu = false; onWebView() },
                        )
                        DropdownMenuItem(
                            text = { Text("Поделиться") },
                            leadingIcon = { Icon(Icons.Rounded.Share, null) },
                            onClick = { menu = false; onShare() },
                        )
                        if (state.isCatalog) {
                            DropdownMenuItem(
                                text = { Text("Где смотреть") },
                                leadingIcon = { Icon(Icons.Rounded.TravelExplore, null) },
                                onClick = { menu = false; onOpenPicker() },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Искать в других источниках") },
                                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                                onClick = { menu = false; onSearch() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** «В библиотеку» as a star; with the own score it grows into «★ 8». */
@Composable
private fun StarButton(favorite: Boolean, score: Int?, onClick: () -> Unit) {
    val colors = Hikari.colors
    val filled = favorite || score != null
    Row(
        Modifier
            .height(52.dp)
            .widthIn(min = 52.dp)
            .clip(CircleShape)
            .background(if (filled) colors.cta else colors.glass)
            .border(1.dp, if (filled) Color.Transparent else colors.glassBorder, CircleShape)
            .clickable(onClickLabel = if (score != null) "Моя оценка $score" else if (favorite) "Библиотека" else "В библиотеку", onClick = onClick)
            .animateContentSize()
            .padding(horizontal = if (score != null) 16.dp else 0.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (filled) Icons.Rounded.Star else Icons.Rounded.StarBorder,
            null,
            tint = if (filled) colors.onCta else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(24.dp),
        )
        if (score != null) {
            Spacer(Modifier.width(4.dp))
            Text("$score", style = MaterialTheme.typography.titleMedium, color = colors.onCta, fontWeight = FontWeight.Bold)
        }
    }
}

/** «Студия: MAPPA» or «Студия / авторы: …»; null when nobody is known. */
internal fun studioLine(state: DetailsState): String? {
    val anime = state.anime ?: return null
    val people = listOfNotNull(anime.author, anime.artist).filter { it.isNotBlank() }.distinct()
    if (people.isEmpty()) return null
    return (if (state.isCatalog) "Студия: " else "Студия / авторы: ") + people.joinToString()
}

/**
 * «Смотреть» floating at the bottom of the page. In the middle it is a pill with the episode; dragged to a side it
 * shrinks to a circle in that corner ([onPlace] keeps the choice). It follows the finger and springs into place.
 */
@Composable
private fun FloatingPlay(
    text: String,
    icon: ImageVector?,
    place: PlayPlace,
    onPlace: (PlayPlace) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Hikari.colors
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val placed by rememberUpdatedState(onPlace)
    var current by remember { mutableStateOf(place) }
    LaunchedEffect(place) { current = place }
    val offset = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var itemWidth by remember { mutableIntStateOf(0) }
    fun bias(p: PlayPlace) = when (p) {
        PlayPlace.START -> -1f
        PlayPlace.CENTER -> 0f
        PlayPlace.END -> 1f
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val width = constraints.maxWidth.toFloat()
        val round = current != PlayPlace.CENTER && !dragging
        Row(
            Modifier
                .align(BiasAlignment(bias(current), 0f))
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .onSizeChanged { itemWidth = it.width }
                .height(56.dp)
                .shadow(if (dragging) 20.dp else 14.dp, CircleShape)
                .clip(CircleShape)
                .background(colors.cta)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onDragEnd = {
                            dragging = false
                            val old = current
                            // Where the middle of the button is now, in thirds of the width.
                            val center = (bias(old) + 1f) / 2f * (width - itemWidth) + itemWidth / 2f + offset.value
                            val next = when {
                                center < width / 3f -> PlayPlace.START
                                center > width * 2f / 3f -> PlayPlace.END
                                else -> PlayPlace.CENTER
                            }
                            val shift = (bias(next) - bias(old)) / 2f * (width - itemWidth)
                            scope.launch {
                                offset.snapTo(offset.value - shift)
                                current = next
                                if (next != old) placed(next)
                                offset.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow))
                            }
                        },
                        onDragCancel = {
                            dragging = false
                            scope.launch { offset.animateTo(0f, spring()) }
                        },
                    ) { change, amount ->
                        change.consume()
                        scope.launch { offset.snapTo(offset.value + amount) }
                    }
                }
                .clickable(onClick = onClick)
                .animateContentSize(spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow))
                .padding(horizontal = if (round) 16.dp else 22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon ?: Icons.Rounded.PlayArrow, text, tint = colors.onCta, modifier = Modifier.size(24.dp))
            if (!round) {
                Spacer(Modifier.width(8.dp))
                Text(text, style = MaterialTheme.typography.labelLarge, color = colors.onCta, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Header(state: DetailsState, look: DetailsLook, onCoverBitmap: (Bitmap) -> Unit) {
    val anime = state.anime
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 56.dp
    DetailsHeaderLayout(
        style = look.header,
        top = top,
        title = anime?.title.orEmpty(),
        subtitle = state.catalog?.originalTitle,
        extra = studioLine(state)?.takeIf { look.studio == StudioPlace.UNDER_TITLE },
        posterScale = look.posterScale,
        titleScale = look.titleScale,
        dim = look.bannerDim,
        chips = { if (look.headerChips) FlowRowChips(state, look) },
        backdrop = { blur ->
            if (anime != null) {
                CoverImage(
                    anime.backgroundUrl ?: anime.thumbnailUrl,
                    anime.source,
                    Modifier.fillMaxSize().then(if (blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(26.dp) else Modifier),
                    alignment = BiasAlignment(0f, -0.3f),
                )
            }
        },
        poster = {
            if (anime != null) {
                CoverImage(anime.thumbnailUrl, anime.source, Modifier.fillMaxSize(), onBitmap = onCoverBitmap)
            } else {
                Box(Modifier.fillMaxSize().shimmer())
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowChips(state: DetailsState, look: DetailsLook) {
    val anime = state.anime ?: return
    HeaderChips(look.header) {
        val info = state.catalog
        if (state.isCatalog) {
            if (info != null) {
                shownScore(state)?.let { InfoChip(it, icon = Icons.Rounded.Star) }
                info.kindAndYear?.let { InfoChip(it) }
                info.statusTitle?.let { InfoChip(it, icon = Icons.Rounded.Schedule) }
                info.episodesText?.let { InfoChip(it) }
                // When the next episode comes in the source it is watched from; Shikimori's (Japanese) date otherwise.
                (releaseText(state) ?: app.hikari.catalog.Schedule.nextEpisodeText(info))?.let { InfoChip(it, icon = Icons.Rounded.Schedule) }
            } else if (state.refreshing) {
                // Score, kind and episodes are on their way: places for them, so the header does not jump.
                listOf(56.dp, 92.dp, 68.dp).forEach { w ->
                    Box(Modifier.width(w).height(28.dp).clip(CircleShape).shimmer())
                }
            } else {
                statusName(anime.status)?.let { InfoChip(it, icon = Icons.Rounded.Schedule) }
            }
        } else {
            statusName(anime.status)?.let { InfoChip(it, icon = Icons.Rounded.Schedule) }
            InfoChip(state.sourceName)
            if (state.episodes.isNotEmpty()) InfoChip(episodesCount(state.episodes.size))
            releaseText(state)?.let { InfoChip(it, icon = Icons.Rounded.Schedule) }
        }
    }
}

/**
 * In place of [count] episodes (six at most) while their names and frames are on the way: rows of the same height,
 * so the list does not jump when they come.
 */
private fun LazyListScope.episodeSkeleton(count: Int) {
    items(count.coerceIn(1, 6), key = { "guide$it" }) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(corner(18))).shimmer())
    }
}

/** Three lines of a description that is still loading. */
@Composable
private fun DescriptionSkeleton() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1f, 0.94f, 0.6f).forEach { width ->
            Box(Modifier.fillMaxWidth(width).height(12.dp).clip(CircleShape).shimmer())
        }
    }
}

@Composable
private fun EpisodesHeader(state: DetailsState, onSort: () -> Unit, onMarkAll: (Boolean) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Серии", style = MaterialTheme.typography.titleLarge)
            val total = if (state.showAll) state.merged.size else state.episodes.size
            if (total > 0) {
                Text(
                    "Просмотрено ${state.seenCount} из $total" + if (state.showAll) " · из всех источников" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onSort) { Icon(Icons.Rounded.SwapVert, "Порядок") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.DoneAll, "Отметить") }
            DropdownMenu(menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(corner(16))) {
                DropdownMenuItem(text = { Text("Отметить все просмотренными") }, onClick = { onMarkAll(true); menu = false })
                DropdownMenuItem(text = { Text("Снять отметки") }, onClick = { onMarkAll(false); menu = false })
            }
        }
    }
}

@Composable
internal fun EpisodeRow(
    ep: EpisodeEntity,
    isTarget: Boolean,
    onClick: () -> Unit,
    onSeen: (Boolean) -> Unit,
    onPreviousSeen: () -> Unit,
    modifier: Modifier = Modifier,
    /** «Все»: the sources that have this episode. */
    sources: List<SourceOption> = emptyList(),
    look: DetailsLook = HikariLook.details,
) {
    var menu by remember { mutableStateOf(false) }
    val colors = Hikari.colors
    val dim = if (ep.seen && look.dimSeen) 0.45f else 1f
    val thumb = ep.previewUrl?.takeIf { look.episodeThumbs }
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(corner(18)))
            .then(if (isTarget) Modifier.background(colors.soft) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = { onSeen(!ep.seen) })
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = if (thumb != null) 92.dp else 52.dp, height = 52.dp)
                .clip(RoundedCornerShape(corner(14)))
                .background(if (isTarget) colors.cta else MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                CoverImage(thumb, null, Modifier.fillMaxSize())
            } else {
                Text(
                    episodeNumberText(ep.episodeNumber) ?: "•",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isTarget) colors.onCta else MaterialTheme.colorScheme.onSurface.copy(alpha = dim),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            // The frame took the place of the number: it goes before the name («5. Название»).
            val name = if (thumb != null) remember(ep.name, ep.episodeNumber) { numberedEpisodeName(ep.name, ep.episodeNumber) } else ep.name
            Text(
                name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = dim),
            )
            val meta = if (!look.episodeMeta) "" else listOfNotNull(
                ep.dateUpload.takeIf { it > 0 }?.let { shortDate(it) },
                ep.scanlator?.takeIf { it.isNotBlank() },
                if (ep.filler) "Филлер" else null,
                if (!ep.seen && ep.lastPositionMs > 0) "остановились на ${formatTime(ep.lastPositionMs)}" else null,
            ).joinToString(" · ")
            if (sources.isNotEmpty() || meta.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    if (sources.isNotEmpty()) {
                        SourceIcons(sources, Modifier.alpha(dim.coerceAtLeast(0.6f)))
                        Spacer(Modifier.width(6.dp))
                    }
                    val text = meta.ifEmpty { if (sources.size == 1) sources.first().name else plural(sources.size, "источник", "источника", "источников") }
                    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = dim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!ep.seen && ep.progress > 0.01f) {
                Spacer(Modifier.height(6.dp))
                ProgressLine(ep.progress, Modifier.fillMaxWidth(0.7f), height = 3.dp, track = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        }
        if (ep.seen) {
            Icon(Icons.Rounded.CheckCircle, "Просмотрено", tint = colors.accent.copy(alpha = 0.8f), modifier = Modifier.size(20.dp))
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Действия", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(corner(16))) {
                DropdownMenuItem(
                    text = { Text(if (ep.seen) "Отметить непросмотренной" else "Отметить просмотренной") },
                    onClick = { onSeen(!ep.seen); menu = false },
                )
                DropdownMenuItem(text = { Text("Отметить эту и предыдущие") }, onClick = { onPreviousSeen(); menu = false })
            }
        }
    }
}


/** «Серия 8 ожидается в четверг» by the rhythm of the source the episodes come from; null — no rhythm to tell. */
internal fun releaseText(state: DetailsState, now: Long = System.currentTimeMillis()): String? {
    val owner = if (state.isCatalog) state.linked else state.anime
    if (owner == null || state.episodes.isEmpty()) return null
    val forecast = app.hikari.data.ReleaseForecast.forecast(state.episodes, owner.status, now) ?: return null
    return app.hikari.data.ReleaseForecast.text(forecast, now)
}

/**
 * The score from «Оценка» in settings: Shikimori's right away, another site's once it is loaded;
 * if that site has no score, Shikimori's is shown with its name.
 */
internal fun shownScore(state: DetailsState): String? {
    val info = state.catalog ?: return null
    val source = state.scoreSource
    if (source == RatingSource.SHIKIMORI) return info.scoreText
    val scores = state.scores ?: return info.scoreText
    val value = formatScore(scores.pick(source)) ?: return info.scoreText?.let { "$it · Shikimori" }
    return "$value · " + source.short
}
