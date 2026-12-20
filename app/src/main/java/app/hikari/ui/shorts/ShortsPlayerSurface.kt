package app.hikari.ui.shorts

import android.graphics.Bitmap
import android.view.TextureView
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.view.LayoutInflater
import app.hikari.R
import app.hikari.catalog.CatalogFilter
import app.hikari.catalog.CatalogGenres
import app.hikari.data.db.CategoryEntity
import app.hikari.ui.home.CatalogFilterConstraints
import app.hikari.ui.home.CatalogFilterContent
import app.hikari.data.ShortsCaptionStyle
import app.hikari.data.ShortsTitleMode
import app.hikari.player.ShortsLengthPreset
import app.hikari.ui.LocalBottomBarPadding
import app.hikari.player.ShortsEpisode
import app.hikari.ui.player.PlaybackSnapshot
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.roundToLong

@Composable
internal fun ShortsPlayerSurface(
    player: Player?,
    cropZoom: Float,
    ambientLight: Boolean,
) {
    // Keep the last image on this page even after its player moves on to preload another clip.
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var videoTexture by remember(player) { mutableStateOf<TextureView?>(null) }
    var palette by remember { mutableStateOf<AmbientPalette?>(null) }
    var rendered by remember(player) { mutableStateOf(false) }
    var showVideo by remember(player) { mutableStateOf(false) }
    var playing by remember(player) { mutableStateOf(player?.isPlaying == true) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { rendered = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(videoTexture, rendered, ambientLight, playing) {
        val texture = videoTexture ?: return@LaunchedEffect
        if (!rendered) return@LaunchedEffect
        val sampler = if (ambientLight) AmbientSampler() else null
        // Cache a real frame once for a return swipe. Only a tiny colour sample is needed during playback.
        var attempts = 0
        do {
            withFrameNanos { }
            if (texture.isAvailable && texture.width > 0 && texture.height > 0) {
                if (!showVideo || !playing) {
                    val scale = min(1f, 480f / maxOf(texture.width, texture.height))
                    val width = (texture.width * scale).toInt().coerceAtLeast(1)
                    val height = (texture.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = texture.getBitmap(width, height)
                    if (bitmap != null && android.graphics.Color.alpha(bitmap.getPixel(width / 2, height / 2)) != 0) {
                        frame = bitmap
                        showVideo = true
                    }
                }
                if (sampler != null) {
                    texture.getBitmap(sampler.bitmap)
                    palette = sampler.sample(texture.width.toFloat() / texture.height)
                }
            }
            if (++attempts >= 3) showVideo = true
            if (showVideo && (!playing || sampler == null)) break
            delay(if (showVideo) 240L else 32L)
        } while (true)
    }

    Box(Modifier.fillMaxSize().clipToBounds().background(Color.Black)) {
        if (ambientLight) palette?.let { ShortsAmbientLight(it, cropZoom) }
        if (player != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize().zIndex(0.2f),
                factory = { viewContext ->
                    (LayoutInflater.from(viewContext).inflate(R.layout.shorts_preview_player_view, null, false) as PlayerView).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setKeepContentOnPlayerReset(true)
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        this.player = player
                        scaleX = cropZoom
                        scaleY = cropZoom
                        videoTexture = videoSurfaceView as? TextureView
                    }
                },
                update = { view ->
                    if (view.player !== player) view.player = player
                    view.scaleX = cropZoom
                    view.scaleY = cropZoom
                    videoTexture = view.videoSurfaceView as? TextureView
                },
                onRelease = { view ->
                    if (videoTexture === view.videoSurfaceView) videoTexture = null
                    view.player = null
                },
            )
        }
        val still = frame
        if (!showVideo && still != null) {
            Image(
                still.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = cropZoom; scaleY = cropZoom }.zIndex(1f),
            )
        }
    }
}

private val ShortsTopInset = 46.dp
private val SeekHeight = 22.dp
private const val EdgeHoldMs = 350L

/** The viewport ends at the fixed settings bar and seek track. Each clip owns its actions. */
@Composable
internal fun ShortsPager(
    pagerState: PagerState,
    feed: List<ShortsEpisode>,
    snapshot: PlaybackSnapshot,
    clipReady: Boolean,
    onSettingsClick: () -> Unit,
    onAddToLibrary: (ShortsEpisode) -> Unit,
    onOpenAnime: (ShortsEpisode) -> Unit,
    onTogglePlayback: () -> Unit,
    onSeek: (Long) -> Unit,
    indices: List<Int> = feed.indices.toList(),
    boostPlayer: Player? = null,
    video: @Composable BoxScope.(Int) -> Unit,
) {
    val page = pagerState.settledPage
    val loading = !clipReady || snapshot.buffering
    val bottomBarPadding = LocalBottomBarPadding.current
    val latestToggle by rememberUpdatedState(onTogglePlayback)
    val canBoost = clipReady && snapshot.playWhenReady && !pagerState.isScrollInProgress
    var boosting by remember { mutableStateOf(false) }
    var controlsVisible by remember(page) { mutableStateOf(false) }

    LaunchedEffect(page, snapshot.isPlaying, controlsVisible) {
        if (controlsVisible) {
            delay(if (snapshot.isPlaying) 650 else 900)
            controlsVisible = false
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            key = { indices[it] },
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
                .padding(top = ShortsTopInset + 48.dp, bottom = bottomBarPadding + SeekHeight / 2)
                .clipToBounds()
                .pointerInput(indices.getOrNull(page), boostPlayer, clipReady, canBoost) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!clipReady || pagerState.isScrollInProgress) return@awaitEachGesture
                        val center = (size.width * 0.22f)..(size.width * 0.78f)
                        if (down.position.x in center) {
                            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                            if (up.position.x in center && up.position.y in (size.height * 0.12f)..(size.height * 0.82f) &&
                                !pagerState.isScrollInProgress
                            ) {
                                up.consume()
                                controlsVisible = true
                                latestToggle()
                            }
                            return@awaitEachGesture
                        }
                        if (!canBoost || boostPlayer == null) return@awaitEachGesture
                        // Both release and a drag claimed by the pager cancel the hold.
                        val ended = withTimeoutOrNull(EdgeHoldMs) {
                            waitForUpOrCancellation()
                            true
                        }
                        if (ended != null || pagerState.isScrollInProgress) return@awaitEachGesture
                        val previous = boostPlayer.playbackParameters
                        try {
                            boostPlayer.setPlaybackSpeed(2f)
                            boosting = true
                            waitForUpOrCancellation()
                        } finally {
                            boosting = false
                            boostPlayer.playbackParameters = previous
                        }
                    }
                },
        ) { slot ->
            val index = indices[slot]
            val item = feed[index]
            Box(Modifier.fillMaxSize()) {
                video(index)
                ShortsClipInfo(item, onAddToLibrary, onOpenAnime)
            }
        }
        ShortsTopBar(onSettingsClick)
        if (boosting) {
            Text(
                "2×",
                modifier = Modifier.align(Alignment.TopCenter).padding(top = ShortsTopInset + 8.dp).zIndex(6f)
                    .background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            )
        }
        if (clipReady && controlsVisible && !pagerState.isScrollInProgress) {
            Box(
                Modifier.align(Alignment.Center)
                    .size(76.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f))
                    .zIndex(2f),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (snapshot.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (snapshot.isPlaying) "Пауза" else "Продолжить",
                    tint = Color.White,
                    modifier = Modifier.size(40.dp),
                )
            }
        }

        val duration = if (clipReady) snapshot.duration.coerceAtLeast(0L) else 0L
        ShortsProgressBar(
            positionMs = if (clipReady) snapshot.position else 0L,
            durationMs = duration,
            loading = loading,
            onSeek = onSeek,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(horizontal = 12.dp).padding(bottom = bottomBarPadding).zIndex(2f),
        )
    }
}

@Composable
private fun BoxScope.ShortsClipInfo(
    item: ShortsEpisode,
    onAddToLibrary: (ShortsEpisode) -> Unit,
    onOpenAnime: (ShortsEpisode) -> Unit,
) {
    Column(
        Modifier.align(Alignment.BottomStart)
            .fillMaxWidth()
            .padding(start = 18.dp, end = 84.dp, bottom = 23.dp)
            .zIndex(2f),
    ) {
        Text(
            item.animeTitle.ifBlank { "Случайное аниме" },
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // Keep the same line heights while the media kind is being fetched.
        Spacer(Modifier.height(5.dp))
        val kindStyle = MaterialTheme.typography.labelSmall
        val kindHeight = with(LocalDensity.current) { kindStyle.lineHeight.toDp() } + 8.dp
        Box(Modifier.height(kindHeight), contentAlignment = Alignment.CenterStart) {
            item.mediaKind?.let { kind ->
                Text(
                    kind,
                    Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.2f))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    color = Color.White,
                    style = kindStyle,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            item.episodeTitle,
            color = Color.White.copy(alpha = 0.84f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    Column(
        Modifier.align(Alignment.BottomEnd)
            .padding(end = 12.dp, bottom = 23.dp)
            .zIndex(2f),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ShortsSideAction(
            icon = if (item.inLibrary) Icons.Rounded.CheckCircle else Icons.Rounded.Add,
            description = if (item.inLibrary) "Уже в библиотеке" else "Добавить в библиотеку",
            active = item.inLibrary,
            accent = true,
            onClick = { onAddToLibrary(item) },
        )
        ShortsSideAction(
            icon = Icons.Rounded.Info,
            description = "Открыть страницу аниме",
            onClick = { onOpenAnime(item) },
        )
    }
}

@Composable
internal fun ShortsTopBar(onSettingsClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, top = ShortsTopInset, end = 16.dp).zIndex(5f),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "ШОРТСЫ",
            Modifier.clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.4f))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
        IconButton(onClick = onSettingsClick) {
            Icon(Icons.Rounded.Tune, contentDescription = "Настройки шортсов", tint = Color.White)
        }
    }
}

@Composable
private fun ShortsSideAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    active: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.46f)),
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (active || accent) MaterialTheme.colorScheme.primary else Color.White,
        )
    }
}

/** Keeps the existing gear/dialog state across feed reloads, including an empty feed. */
@Composable
internal fun ShortsQuickPrefsHost(
    onVisibilityChange: (Boolean) -> Unit,
    content: @Composable (openQuickPrefs: () -> Unit) -> Unit,
    sheet: @Composable (closeQuickPrefs: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    content {
        if (!open) {
            open = true
            onVisibilityChange(true)
        }
    }
    if (open) sheet {
        if (open) {
            open = false
            onVisibilityChange(false)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShortsSettingsSheet(
    cropZoom: Float,
    clipLengthSeconds: Int,
    ambientLight: Boolean,
    onDismiss: () -> Unit,
    onCropZoomChange: (Float) -> Unit,
    onClipLengthChange: (Int) -> Unit,
    onAmbientLightChange: (Boolean) -> Unit,
    modelState: ModelState,
    captionError: String?,
    captionStatus: String?,
    captionStyle: ShortsCaptionStyle,
    onCaptionStyleChange: (ShortsCaptionStyle) -> Unit,
    captionHeight: Int,
    onCaptionHeightChange: (Int) -> Unit,
    onModelChange: (CaptionModel?) -> Unit,
    titleMode: ShortsTitleMode,
    titleFilter: CatalogFilter,
    adult: Boolean,
    filterLists: List<CategoryEntity>,
    onFeedPrefsChange: (ShortsTitleMode, CatalogFilter) -> Unit,
) {
    var localZoom by remember(cropZoom) { mutableFloatStateOf(cropZoom) }
    var mode by remember { mutableStateOf(titleMode) }
    var filter by remember { mutableStateOf(titleFilter) }
    var advanced by remember { mutableStateOf(false) }
    var finishing by remember { mutableStateOf(false) }
    val finish = {
        if (!finishing) {
            finishing = true
            if (mode != titleMode || filter != titleFilter) onFeedPrefsChange(mode, filter)
            onDismiss()
        }
    }
    ModalBottomSheet(onDismissRequest = finish,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        if (advanced) {
            Column(Modifier.fillMaxWidth()) {
                TextButton(onClick = { advanced = false }, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text("Назад к настройкам Shorts")
                }
                CatalogFilterContent(
                    filter = filter,
                    onChange = { filter = it },
                    onReset = { filter = CatalogFilter() },
                    onApply = finish,
                    adult = adult,
                    lists = filterLists,
                    constraints = shortsCatalogFilterConstraints(mode),
                )
            }
            return@ModalBottomSheet
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Настройки шортсов", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = finish) { Text("Готово") }
            }
            Spacer(Modifier.height(18.dp))
            Text("Подборка тайтлов", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ShortsTitleMode.entries.forEach { choice ->
                    FilterChip(
                        selected = mode == choice,
                        onClick = { mode = choice },
                        label = { Text(choice.title) },
                    )
                }
            }
            Text(mode.description + " Серия выбирается случайно.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            Text("Жанры", style = MaterialTheme.typography.titleSmall)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val genres = CatalogGenres.genres + if (adult) CatalogGenres.adult else emptyList()
                for (genre in genres) {
                    val included = genre.id in filter.genres
                    val excluded = genre.id in filter.excludedGenres
                    FilterChip(
                        selected = included,
                        onClick = {
                            filter = filter.copy(
                                genres = if (included) filter.genres - genre.id else filter.genres + genre.id,
                                excludedGenres = filter.excludedGenres - genre.id,
                            )
                        },
                        label = { Text(if (excluded) "Без: ${genre.title}" else genre.title) },
                    )
                }
            }
            TextButton(onClick = { advanced = true }) {
                Text(if (filter.activeCount == 0) "Больше фильтров" else "Больше фильтров (${filter.activeCount})")
            }
            Text("Подборка обновится, когда закроешь настройки.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(18.dp))
            CaptionOptions(modelState, captionError, onModelChange)
            if (modelState.selected != null && modelState.downloading == null && captionError == null && captionStatus != null) {
                Text(captionStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(12.dp))
            CaptionStylePicker(captionStyle, captionHeight, onCaptionHeightChange, onCaptionStyleChange)
            Spacer(Modifier.height(18.dp))
            Text("Кадрирование · " + "%.1f".format(localZoom) + "×", style = MaterialTheme.typography.titleSmall)
            Text("Увеличь кадр или верни исходный масштаб", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = localZoom,
                onValueChange = { localZoom = it },
                onValueChangeFinished = { onCropZoomChange(localZoom) },
                valueRange = 1f..1.6f,
                steps = 5,
            )
            Spacer(Modifier.height(8.dp))
            Text("Длина фрагмента", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShortsLengthPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = ShortsLengthPreset.fromSeconds(clipLengthSeconds) == preset,
                        onClick = { onClipLengthChange(preset.seconds) },
                        label = { Text(preset.title) },
                    )
                }
            }
            Text("Длинный фрагмент может длиться до пяти минут.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Ambient Light", style = MaterialTheme.typography.titleSmall)
                    Text("Подсветка по краям меняет цвет вместе с видео", style = MaterialTheme.typography.bodySmall)
                }
                androidx.compose.material3.Switch(
                    checked = ambientLight,
                    onCheckedChange = onAmbientLightChange,
                )
            }
        }
    }
}

private fun shortsCatalogFilterConstraints(mode: ShortsTitleMode) = CatalogFilterConstraints(
    selectionDescription = "По умолчанию действует режим «${mode.title}». Сортировка меняет подбор тайтлов, а серии всё равно выбираются случайно.",
    allowSortOverride = true,
    allowedStatuses = if (mode == ShortsTitleMode.ONGOING) emptySet() else setOf("ongoing", "released", "latest"),
    minScore = 7.takeIf { mode == ShortsTitleMode.BEST },
    excludedKinds = setOf("music", "pv", "cm"),
)

@Composable
private fun ShortsProgressBar(
    positionMs: Long,
    durationMs: Long,
    loading: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableFloatStateOf(0f) }
    var dragging by remember(loading, durationMs) { mutableStateOf(false) }
    val density = LocalDensity.current
    val trackHeight = with(density) { 2.dp.toPx() }
    val latestSeek by rememberUpdatedState(onSeek)
    val loadingTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "shorts-progress-loading")
    val loadingAlpha by loadingTransition.animateFloat(
        initialValue = 0.28f,
        targetValue = 0.95f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(720),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "shorts-progress-loading-alpha",
    )
    Box(
        modifier.height(SeekHeight)
            .semantics { contentDescription = "Перемотка" }
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(durationMs, widthPx, loading) {
                if (loading || durationMs <= 0L) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    dragging = true
                    fun seek(x: Float) {
                        if (widthPx <= 0f) return
                        val fraction = (x / widthPx).coerceIn(0f, 1f)
                        latestSeek((durationMs * fraction).roundToLong())
                    }
                    seek(down.position.x)
                    down.consume()
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (change.positionChange() != androidx.compose.ui.geometry.Offset.Zero) seek(change.position.x)
                        change.consume()
                    } while (event.changes.any { it.pressed })
                    dragging = false
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
            val fraction = (positionMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
            if (loading) {
                drawLine(
                    color = Color.White.copy(alpha = loadingAlpha),
                    start = androidx.compose.ui.geometry.Offset(0f, size.height / 2f),
                    end = androidx.compose.ui.geometry.Offset(size.width, size.height / 2f),
                    strokeWidth = trackHeight,
                    cap = StrokeCap.Round,
                )
                return@Canvas
            }
            drawLine(
                color = Color.White.copy(alpha = 0.4f),
                start = androidx.compose.ui.geometry.Offset(0f, size.height / 2f),
                end = androidx.compose.ui.geometry.Offset(size.width, size.height / 2f),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = Color.White,
                start = androidx.compose.ui.geometry.Offset(0f, size.height / 2f),
                end = androidx.compose.ui.geometry.Offset(size.width * fraction, size.height / 2f),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round,
            )
            if (dragging) {
                drawCircle(
                    Color.White,
                    radius = with(density) { 5.dp.toPx() },
                    center = androidx.compose.ui.geometry.Offset(size.width * fraction, size.height / 2f),
                )
            }
        }
    }
}
