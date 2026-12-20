@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import app.hikari.ui.favorites.ListPickerDialog
import app.hikari.data.db.CategoryEntity
import app.hikari.player.ShortsEpisode
import app.hikari.ui.player.rememberPlaybackSnapshot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun reachedClipEnd(positionMs: Long, durationMs: Long): Boolean =
    durationMs > 0 && positionMs > 0 && positionMs >= durationMs - 500L

// The media source is clipped, so zero is the beginning of this excerpt.
internal fun Player.replayCompletedClip(durationMs: Long): Boolean {
    if (!reachedClipEnd(currentPosition, durationMs)) return false
    seekTo(0L)
    return true
}

@Composable
internal fun ShortsScreen(session: ShortsSession, onOpenAnime: (Long) -> Unit) {
    val sessionState by session.state.collectAsStateWithLifecycle()
    val settings by session.settings.collectAsStateWithLifecycle()
    val models by session.models.state.collectAsStateWithLifecycle()
    val captionError by session.captions.error.collectAsStateWithLifecycle()
    val captionStatus by session.captions.status.collectAsStateWithLifecycle()
    val model = models.selected
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val players = sessionState.players
    val player = players?.active
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    // Apply the persisted gear selection once; the session drains the preceding feed.
    LaunchedEffect(session, settings.shortsTitleMode, settings.shortsFilter) { session.start() }
    LaunchedEffect(session, sessionState.feedNotice, sessionState.episodes.isNotEmpty()) {
        if (sessionState.episodes.isNotEmpty()) sessionState.feedNotice?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    var listSelection by remember(session) { mutableStateOf<ShortsLibrarySelection?>(null) }
    val retriedAsHls = remember(session, session.generation) { mutableSetOf<Int>() }
    val feed = sessionState.episodes
    val indices = remember(feed.size, sessionState.failed) { sessionState.visibleIndices() }
    val latestIndices by rememberUpdatedState(indices)
    val pagerState = androidx.compose.runtime.key(session.generation) {
        rememberPagerState(initialPage = indices.indexOf(session.lastViewedIndex).coerceAtLeast(0)) { indices.size }
    }
    val page = indices.getOrNull(pagerState.settledPage)
    LaunchedEffect(session, model, lifecycle, player != null) {
        if (model != null && player != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { session.captions.run(model) }
        }
    }
    // Only a change of clip identity should start playback. Failed entries leave their slot to the next clip.
    LaunchedEffect(session, session.generation, player != null, page) {
        if (page == null || player == null) return@LaunchedEffect
        session.pauseAndRemember()
        session.prefetchAhead(page)
        val prepared = session.awaitPrepared(page)
        if (latestIndices.getOrNull(pagerState.settledPage) != page) return@LaunchedEffect
        if (prepared != null && page !in session.state.value.failed) {
            session.play(prepared, session.savedPosition(page))
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.setQuickPrefsOpen(false, resumePrevious = false)
            session.pauseAndRemember()
        }
    }

    // Observe both players across the handoff. A preview error is retried only on selection.
    DisposableEffect(session, session.generation, players != null) {
        if (players == null) return@DisposableEffect onDispose { }
        fun observe(observed: Player) = object : Player.Listener {
            fun activeIndex(): Int? = session.state.value.players
                ?.takeIf { it.active === observed && it.activeIndex == latestIndices.getOrNull(pagerState.settledPage) }?.activeIndex

            private var playedIndex: Int? = null

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) playedIndex = activeIndex()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState != Player.STATE_ENDED) return
                val current = activeIndex() ?: return
                if (!observed.playWhenReady || current in session.state.value.failed) return
                val duration = session.state.value.prepared[current]?.clip?.durationMs ?: return
                val played = playedIndex == current
                playedIndex = null
                if (!played || !observed.replayCompletedClip(duration)) {
                    session.markFailed(current)
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val current = activeIndex() ?: return
                val prepared = session.state.value.prepared[current]
                if (prepared != null && error.errorCode in PARSING_ERRORS && retriedAsHls.add(current)) {
                    session.play(prepared, observed.currentPosition.coerceAtLeast(0L), asHls = true)
                } else {
                    session.markFailed(current)
                }
            }
        }
        val listeners = listOf(players.active, players.standby).associateWith { observe(it) }
        listeners.forEach { (observed, listener) -> observed.addListener(listener) }
        onDispose { listeners.forEach { (observed, listener) -> observed.removeListener(listener) } }
    }

    val snapshot = player?.let { rememberPlaybackSnapshot(it) }
    // A server can hang without reporting a playback error. Only time out the visible, playing request.
    LaunchedEffect(player, page, players?.activeIndex, snapshot?.buffering, snapshot?.playWhenReady, lifecycle) {
        if (player == null || page == null || page != players.activeIndex ||
            snapshot?.buffering != true || !snapshot.playWhenReady
        ) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(25_000)
            if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING &&
                session.state.value.players?.activeIndex == page && latestIndices.getOrNull(pagerState.settledPage) == page
            ) session.markFailed(page)
        }
    }
    ShortsQuickPrefsHost(
        onVisibilityChange = { session.setQuickPrefsOpen(it) },
        content = { onSettingsClick ->
            if (indices.isEmpty() || player == null || snapshot == null) {
                ShortsEmptyState(
                    loading = sessionState.loading,
                    unavailable = feed.isNotEmpty() || player == null,
                    retry = session::retryFeed,
                    notice = sessionState.feedNotice,
                    onSettingsClick = onSettingsClick,
                )
            } else ShortsPager(
                pagerState = pagerState,
                feed = feed,
                snapshot = snapshot,
                clipReady = players.activeIndex == page,
                indices = indices,
                onSettingsClick = onSettingsClick,
                onAddToLibrary = { episode ->
                    scope.launch {
                        val (categories, currentCategory) = session.libraryListSelection(episode.libraryAnimeId)
                        listSelection = ShortsLibrarySelection(episode, categories, currentCategory)
                    }
                },
                onOpenAnime = { onOpenAnime(it.libraryAnimeId) },
                onTogglePlayback = { session.setPlaying(!player.isPlaying) },
                onSeek = session::seekTo,
                boostPlayer = player,
            ) { index ->
                ShortsPlayerSurface(
                    player = players.forPage(index),
                    cropZoom = settings.shortsCropZoom,
                    ambientLight = settings.shortsAmbientLight,
                )
                if (model != null && index == players.activeIndex && index !in sessionState.failed) {
                    sessionState.prepared[index]?.let {
                        ShortCaption(player, model, it.mediaItem.mediaId, settings.shortsCaptionStyle, session.captions.lines,
                            settings.shortsCaptionHeight)
                    }
                }
            }
        },
        sheet = { onDismiss ->
            val filterLists by session.filterLists.collectAsStateWithLifecycle(initialValue = emptyList())
            ShortsSettingsSheet(
                cropZoom = settings.shortsCropZoom,
                clipLengthSeconds = settings.shortsDurationSeconds,
                ambientLight = settings.shortsAmbientLight,
                onDismiss = onDismiss,
                onCropZoomChange = session::setCropZoom,
                onClipLengthChange = session::setClipLengthSeconds,
                onAmbientLightChange = session::setAmbientLight,
                modelState = models,
                captionError = captionError,
                captionStatus = captionStatus,
                captionStyle = settings.shortsCaptionStyle,
                onCaptionStyleChange = session::setCaptionStyle,
                captionHeight = settings.shortsCaptionHeight,
                onCaptionHeightChange = session::setCaptionHeight,
                onModelChange = session.models::select,
                titleMode = settings.shortsTitleMode,
                titleFilter = settings.shortsFilter,
                adult = settings.showNsfw,
                filterLists = filterLists,
                onFeedPrefsChange = session::setFeedPrefs,
            )
        },
    )
    listSelection?.let { selection ->
        ListPickerDialog(
            title = "Куда добавить «" + selection.episode.animeTitle + "»?",
            categories = selection.categories,
            current = selection.current,
            onPick = { categoryId ->
                session.addToLibrary(selection.episode, categoryId)
                listSelection = null
            },
            onCreate = session::createLibraryList,
            onDismiss = { listSelection = null },
        )
    }
}

private data class ShortsLibrarySelection(
    val episode: ShortsEpisode,
    val categories: List<CategoryEntity>,
    val current: Long?,
)

private val PARSING_ERRORS = setOf(
    androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
)

@Composable
internal fun ShortsEmptyState(
    loading: Boolean,
    unavailable: Boolean,
    retry: () -> Unit,
    notice: String? = null,
    onSettingsClick: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.align(Alignment.TopCenter)) { ShortsTopBar(onSettingsClick) }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 28.dp)) {
            if (loading) {
                CircularProgressIndicator(color = Color.White)
                Spacer(Modifier.height(18.dp))
                Text("Подготавливаем ленту…", color = Color.White)
            } else if (notice != null) {
                Text(notice, style = MaterialTheme.typography.titleMedium, color = Color.White)
                Spacer(Modifier.height(12.dp))
                androidx.compose.material3.Button(onClick = retry) { Text("Обновить Shorts") }
            } else if (unavailable) {
                Text("Нет доступных роликов", style = MaterialTheme.typography.titleLarge, color = Color.White)
                Spacer(Modifier.height(12.dp))
                androidx.compose.material3.Button(onClick = retry) { Text("Обновить ленту") }
            } else {
                Text("Пока нет доступных серий", style = MaterialTheme.typography.titleLarge, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Добавь аниме из видеоисточника и загрузи для него список серий.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                )
            }
        }
    }
}
