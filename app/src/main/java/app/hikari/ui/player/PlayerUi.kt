// Media3's player API is marked @UnstableApi: this file uses it knowingly, without passing the
// requirement on to its callers. Kotlin's own @OptIn does not apply to a Java marker like this one.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.compose.runtime.derivedStateOf
import android.content.Context
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay30
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TextDecrease
import androidx.compose.material.icons.rounded.TextIncrease
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoSettings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Density
import app.hikari.data.PlayerControl
import app.hikari.data.PlayerZone
import app.hikari.data.TapAction
import app.hikari.R
import app.hikari.data.AppSettings
import app.hikari.ui.components.ProgressLine
import app.hikari.ui.theme.Hikari
import app.hikari.util.episodeNumberText
import app.hikari.util.formatTime
import app.hikari.util.languageName
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Compose-friendly mirror of the player state. */
@Stable
class PlaybackSnapshot {
    var isPlaying by mutableStateOf(false)
    var playWhenReady by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var ended by mutableStateOf(false)

    /** A frame of the video opened last was shown: until then a torrent is still loading, whatever the player says. */
    var firstFrame by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var buffered by mutableLongStateOf(0L)
    var tracks by mutableStateOf(Tracks.EMPTY)
    var speed by mutableFloatStateOf(1f)

    fun sync(player: Player) {
        isPlaying = player.isPlaying
        playWhenReady = player.playWhenReady
        buffering = player.playbackState == Player.STATE_BUFFERING
        ended = player.playbackState == Player.STATE_ENDED
        syncPosition(player)
        tracks = player.currentTracks
        speed = player.playbackParameters.speed
    }

    fun syncPosition(player: Player) {
        position = player.currentPosition.coerceAtLeast(0)
        buffered = player.bufferedPosition.coerceAtLeast(0)
        val d = player.duration
        duration = if (d == C.TIME_UNSET || d < 0) 0L else d
    }
}

@Composable
fun rememberPlaybackSnapshot(player: Player, separateAudio: Player? = null): PlaybackSnapshot {
    val snapshot = remember(player) { PlaybackSnapshot() }
    DisposableEffect(player, separateAudio) {
        fun update() {
            snapshot.sync(player)
            if (separateAudio != null) snapshot.tracks = Tracks(player.currentTracks.groups + separateAudio.currentTracks.groups)
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_RENDERED_FIRST_FRAME)) snapshot.firstFrame = true
                update()
            }
        }
        update()
        player.addListener(listener)
        separateAudio?.addListener(listener)
        onDispose {
            player.removeListener(listener)
            separateAudio?.removeListener(listener)
        }
    }
    LaunchedEffect(player) {
        while (true) {
            snapshot.syncPosition(player)
            delay(if (snapshot.isPlaying) 200 else 500)
        }
    }
    return snapshot
}

enum class PlayerPanel(val title: String) {
    /** Every video of every server, as the source lists them. */
    Quality("Видео"),

    /** Several dubs: the qualities of the dub playing now, «Лучшее» first. */
    QualityPick("Качество"),

    /** Several dubs: the dubs, only the ones in the chosen quality. */
    Dub("Озвучка"),
    OtherDub("Озвучки из других источников"),
    OtherQuality("Качество из других источников"),
    Subtitles("Субтитры"),
    Audio("Аудиодорожки"),
    Speed("Скорость"),
    Episodes("Серии"),
    Settings("Настройки плеера"),
    Layout("Кнопки плеера"),
    More("Ещё"),
}

internal val ResizeModes = listOf(
    AspectRatioFrameLayout.RESIZE_MODE_FIT to "Вписать",
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Заполнить",
    AspectRatioFrameLayout.RESIZE_MODE_FILL to "Растянуть",
)

internal val Speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

internal val PlayerPanelBackground = Color(0xF20E0E14)
internal val GlassFill = Color.White.copy(alpha = 0.13f)
internal val GlassStroke = Color.White.copy(alpha = 0.10f)

@Composable
private fun ShortsHeader(title: String, episode: String, visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(260)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.74f), Color.Transparent)))
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 32.dp),
        ) {
            Text("ШОРТСЫ · 28 СЕК", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.76f))
            Text(title.ifBlank { "Случайное аниме" }, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (episode.isNotBlank()) {
                Text(episode, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("↑ следующий   ↓ предыдущий", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.76f))
        }
    }
}

@Composable
fun PlayerScreen(
    state: PlayerState,
    player: Player,
    settings: AppSettings,
    inPip: Boolean,
    actions: PlayerActions,
    surface: (@Composable () -> Unit)? = null,
    initialPanel: PlayerPanel? = null,
    initiallyLocked: Boolean = false,
    shortsMode: Boolean = false,
    shortsReady: Boolean = true,
    onShortsSwipe: ((next: Boolean) -> Unit)? = null,
) {
    val snapshot = rememberPlaybackSnapshot(player, actions.separateAudio)
    var controlsVisible by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf(initialPanel) }
    var lastPanel by remember { mutableStateOf(initialPanel?.takeIf { it != PlayerPanel.Layout } ?: PlayerPanel.Quality) }
    /** Where «Назад» of the full-screen button editor leads. */
    var layoutReturn by remember { mutableStateOf<PlayerPanel?>(PlayerPanel.Settings) }
    var resizeIndex by rememberSaveable { mutableIntStateOf(settings.resizeMode.coerceIn(0, ResizeModes.lastIndex)) }
    var interaction by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf<String?>(null) }
    var flashIcon by remember { mutableStateOf(Icons.Rounded.AspectRatio) }
    var flashTick by remember { mutableIntStateOf(0) }
    var boosting by remember { mutableStateOf(false) }
    var speedBeforeBoost by remember { mutableFloatStateOf(1f) }
    var locked by rememberSaveable { mutableStateOf(initiallyLocked) }
    var unlockVisible by remember { mutableStateOf(initiallyLocked) }
    var unlockTick by remember { mutableIntStateOf(0) }
    var muted by remember { mutableStateOf(false) }

    val quickSyncing = actions.quickSyncing
    var sawQuickSync by remember(state.playback?.token) { mutableStateOf(false) }
    var quickSyncResult by remember(state.playback?.token) { mutableStateOf("") }
    LaunchedEffect(state.playback?.token, quickSyncing) {
        if (quickSyncing) {
            sawQuickSync = true
            quickSyncResult = ""
        } else if (sawQuickSync) {
            sawQuickSync = false
            quickSyncResult = actions.syncStatus
            delay(5_000)
            quickSyncResult = ""
        }
    }
    val error = state.error?.takeIf { state.status == null }
    // A torrent is loading until its picture shows: the speed and the peers stay under the spinner till then (the
    // player may stop buffering a moment before, while the dubs and the first frames are still on their way).
    LaunchedEffect(state.playback?.token) { snapshot.firstFrame = false }
    val torrentOpening = state.torrentStats != null && state.playback != null && !snapshot.firstFrame && snapshot.playWhenReady &&
        (snapshot.tracks.isEmpty || snapshot.tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }) &&
        // Playing on for seconds: it has started, whatever the frame news.
        !(snapshot.isPlaying && snapshot.position > state.playback.startPositionMs + 3_000)
    val loading = error == null && !state.awaitingTorrentChoice &&
        (quickSyncing || state.status != null || state.playback == null || (snapshot.buffering && snapshot.playWhenReady) || torrentOpening)
    val seekStepMs = settings.seekStepSec.coerceAtLeast(1) * 1000L
    var nextUpDismissed by remember { mutableStateOf<String?>(null) }
    // The episode is over with «Автовоспроизведение»: the countdown to the next one (the ending has its own corner).
    val nextUpRaw by remember(state.playback, state.hasNext, error, settings.autoplayNext, shortsMode) {
        derivedStateOf { nextUpKey(!shortsMode && settings.autoplayNext, !shortsMode && state.hasNext && error == null, state.playback?.episodeId, null, snapshot.ended) }
    }
    val nextUp = nextUpRaw?.takeIf { it != nextUpDismissed }

    fun touch() {
        interaction++
    }

    fun openPanel(p: PlayerPanel) {
        if (p == PlayerPanel.Layout) {
            if (panel != PlayerPanel.Layout) layoutReturn = panel
        } else {
            lastPanel = p
        }
        panel = p
        touch()
    }

    fun showFlash(text: String, icon: ImageVector = Icons.Rounded.AspectRatio) {
        flash = text
        flashIcon = icon
        flashTick++
    }

    LaunchedEffect(actions.syncing) {
        if (actions.syncing && !inPip && !locked) {
            showFlash("Подгоняем озвучку…", Icons.AutoMirrored.Rounded.VolumeUp)
        }
    }

    fun seekBy(delta: Long) {
        if (shortsMode && !shortsReady) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + delta).coerceIn(0, duration))
    }

    fun cycleResize() {
        val next = (resizeIndex + 1) % ResizeModes.size
        resizeIndex = next
        actions.editSettings { it.setResizeMode(next) }
        showFlash(ResizeModes[next].second)
    }

    fun showUnlock() {
        unlockVisible = true
        unlockTick++
    }

    LaunchedEffect(controlsVisible, snapshot.isPlaying, panel, scrubbing, interaction, settings.controlsHideMs) {
        if (controlsVisible && snapshot.isPlaying && panel == null && !scrubbing && settings.controlsHideMs > 0) {
            delay(settings.controlsHideMs.toLong())
            controlsVisible = false
        }
    }
    LaunchedEffect(flashTick) {
        if (flash != null) {
            delay(1_200)
            flash = null
        }
    }
    LaunchedEffect(unlockTick, locked) {
        if (locked && unlockVisible) {
            delay(2_500)
            unlockVisible = false
        }
    }
    LaunchedEffect(inPip) {
        if (inPip) panel = null
    }
    LaunchedEffect(state.awaitingTorrentChoice, inPip, locked) {
        if (state.awaitingTorrentChoice && !inPip && !locked) openPanel(PlayerPanel.Quality)
    }
    BackHandler(enabled = locked) { showUnlock() }
    BackHandler(enabled = !locked && panel != null) {
        panel = if (panel == PlayerPanel.Layout) layoutReturn else null
    }

    // The marked part playing now (opening, ending, recap); read through derivedStateOf — it changes rarely.
    val chapter by remember(state.playback, state.chapters, scrubbing, error, shortsMode) {
        derivedStateOf { if (!shortsMode && state.playback != null && !scrubbing && error == null) state.chapters.skippableAt(snapshot.position) else null }
    }
    // Parts skipped once (or whose skip was cancelled) are left alone in this episode, so seeking back into them works.
    val skipHandled = remember(state.episode?.id) { mutableStateMapOf<Double, Boolean>() }
    var skippedNote by remember { mutableStateOf<TimeStamp?>(null) }
    var skippedTick by remember { mutableIntStateOf(0) }
    val current = chapter
    val autoNow = current != null && skipHandled[current.start] != true && autoSkips(current.type, settings)
    // The ending with «Автовоспроизведение»: skipping it goes to the next episode.
    val endingToNext = current?.type == ChapterType.Ending && settings.autoplayNext && state.hasNext

    fun skipPart(stamp: TimeStamp, auto: Boolean) {
        skipHandled[stamp.start] = true
        player.seekTo((stamp.end * 1000).toLong())
        if (auto) {
            skippedNote = stamp
            skippedTick++
        }
    }
    // In the mini window and with the screen locked nothing can be tapped: skipped at once.
    LaunchedEffect(autoNow, inPip, locked) {
        val stamp = current
        if (autoNow && stamp != null && (inPip || locked)) {
            if (endingToNext) actions.next() else skipPart(stamp, auto = true)
        }
    }
    LaunchedEffect(skippedTick) {
        if (skippedNote != null) {
            delay(SKIPPED_NOTE_MS)
            skippedNote = null
        }
    }
    val nearEnd by remember(state.playback, state.hasNext, shortsMode) {
        derivedStateOf {
            !shortsMode && state.playback != null && state.hasNext && !snapshot.ended && snapshot.duration > 0 &&
                snapshot.duration - snapshot.position in 1..90_000
        }
    }
    val skipCorner: SkipCorner? = when {
        error != null -> null
        nextUp != null -> SkipCorner.Ended(nextUp)
        current != null && autoNow -> SkipCorner.Counting(current, next = endingToNext)
        current != null -> SkipCorner.Manual(current, auto = autoSkips(current.type, settings), next = endingToNext)
        skippedNote != null -> SkipCorner.Skipped(skippedNote!!)
        nearEnd -> SkipCorner.Next
        else -> null
    }

    val choices = remember(state.hosters) { state.hosters.videoChoices() }
    val env = ControlEnv(
        state = state,
        choices = choices,
        snapshot = snapshot,
        loading = loading,
        settings = settings,
        resizeLabel = ResizeModes[resizeIndex].second,
        muted = muted,
        actions = actions,
        shortsMode = shortsMode,
        onPlayPause = {
            if (!shortsMode || shortsReady) {
                actions.beforeUserPlayPause()
                when {
                    snapshot.ended -> player.seekTo(0).also { player.play() }
                    player.isPlaying -> player.pause()
                    else -> player.play()
                }
                touch()
            }
        },
        onSeekBy = { delta ->
            seekBy(delta)
            touch()
        },
        onResize = {
            cycleResize()
            touch()
        },
        onPanel = ::openPanel,
        onLock = {
            locked = true
            panel = null
            showUnlock()
        },
        onMute = {
            muted = !muted
            runCatching { player.volume = if (muted) 0f else 1f }
            showFlash(if (muted) "Без звука" else "Звук включён", if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp)
            touch()
        },
        onRotate = {
            actions.rotate()
            touch()
        },
        onToggleRemaining = {
            actions.editSettings { it.setShowRemaining(!settings.showRemaining) }
            touch()
        },
    )

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (surface != null) {
            surface()
        } else {
            VideoSurface(
                player = player,
                resizeMode = ResizeModes[resizeIndex].first,
                subtitleScale = settings.subtitleScale,
                raiseSubtitles = controlsVisible && !inPip && !locked,
                onBound = actions::onVideoOutputBound,
            )
        }
        if (shortsMode && !shortsReady) {
            Column(
                Modifier.fillMaxSize().background(Color.Black),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                GradientSpinner(Modifier.size(56.dp))
                Spacer(Modifier.height(16.dp))
                Text("Подбираем случайный фрагмент…", color = Color.White.copy(alpha = 0.84f), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!inPip && locked) {
            LockedLayer(
                unlockVisible = unlockVisible,
                onTap = ::showUnlock,
                onUnlock = {
                    locked = false
                    unlockVisible = false
                    controlsVisible = true
                    touch()
                },
            )
        } else if (!inPip) {
            GestureLayer(
                modifier = Modifier.fillMaxSize(),
                settings = settings,
                actions = actions,
                position = { player.currentPosition.coerceAtLeast(0) },
                duration = { player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L },
                onTap = {
                    controlsVisible = !controlsVisible
                    touch()
                },
                onSeekBy = ::seekBy,
                onSeekTo = { if (!shortsMode || shortsReady) player.seekTo(it) },
                onTogglePlay = {
                    if (!shortsMode || shortsReady) {
                        actions.beforeUserPlayPause()
                        if (player.isPlaying) player.pause() else player.play()
                    }
                },
                onResize = ::cycleResize,
                onShortsSwipe = onShortsSwipe,
                onBoost = { start ->
                    if (start) {
                        speedBeforeBoost = player.playbackParameters.speed
                        player.setPlaybackSpeed(settings.holdSpeed)
                        boosting = true
                    } else {
                        player.setPlaybackSpeed(speedBeforeBoost)
                        boosting = false
                    }
                },
            )

            AnimatedVisibility(
                visible = (controlsVisible || error != null) && (!shortsMode || shortsReady || error != null),
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(260)),
            ) {
                Controls(
                    env = env,
                    showCenter = !quickSyncing && error == null && !state.awaitingTorrentChoice && (!shortsMode || shortsReady),
                    onSeekTo = { player.seekTo(it) },
                    onScrubbing = {
                        scrubbing = it
                        touch()
                    },
                )
            }
        }

        if (!inPip) {
            if (shortsMode) {
                ShortsHeader(
                    title = state.animeTitle,
                    episode = state.episodeTitle,
                    visible = controlsVisible,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            if (state.awaitingTorrentChoice && panel == null && !locked) {
                Box(Modifier.align(Alignment.Center)) {
                    ActionChip("Выбрать раздачу", Icons.Rounded.VideoSettings, { openPanel(PlayerPanel.Quality) }, primary = true)
                }
            }
            if (loading) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    GradientSpinner(Modifier.size(64.dp))
                    // A torrent that buffers says how many peers send it and how fast.
                    val loadingLabel = if (quickSyncing) "Синхронизируем озвучку…"
                        else state.status ?: state.torrentStats?.takeIf { snapshot.buffering || torrentOpening }
                    loadingLabel?.let {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.85f),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = 420.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.Black.copy(alpha = 0.45f))
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            if (!locked && !quickSyncing && quickSyncResult.isNotBlank()) {
                Text(
                    quickSyncResult,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp, start = 16.dp, end = 16.dp)
                        .widthIn(max = 420.dp).clip(RoundedCornerShape(18.dp))
                        .background(Color.Black.copy(alpha = 0.8f)).padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }

            // A locked screen shows only the countdown to the next episode, without buttons.
            if (!locked || skipCorner is SkipCorner.Ended) {
                SkipCornerView(
                    corner = skipCorner,
                    controlsVisible = controlsVisible,
                    playing = snapshot.isPlaying,
                    interactive = !locked,
                    onSkip = { stamp, next ->
                        if (next) {
                            skipHandled[stamp.start] = true
                            actions.next()
                        } else {
                            skipPart(stamp, auto = skipCorner is SkipCorner.Counting)
                        }
                    },
                    // «✕»: this one is watched; «Автопропуск» stays on for the next ones.
                    onCancel = { skipHandled[it.start] = true },
                    onUndo = { stamp ->
                        skippedNote = null
                        player.seekTo((stamp.start * 1000).toLong())
                    },
                    onNext = actions::next,
                    onDismissEnded = { nextUpDismissed = nextUp },
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }

            AnimatedVisibility(
                visible = boosting || flash != null,
                enter = fadeIn() + scaleIn(initialScale = 0.9f),
                exit = fadeOut() + scaleOut(targetScale = 0.9f),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp),
            ) {
                GlassLabel(
                    text = if (boosting) "${speedText(settings.holdSpeed)} скорость" else flash.orEmpty(),
                    icon = if (boosting) Icons.Rounded.FastForward else flashIcon,
                )
            }

            if (error != null && !locked) {
                val hasOtherVideos = state.hasOtherVideos()
                ErrorCard(
                    message = error,
                    primaryRecovery = primaryPlayerRecovery(state.errorRecovery, hasOtherVideos),
                    hasVideos = hasOtherVideos,
                    hasNext = shortsMode || state.hasNext,
                    nextLabel = if (shortsMode) "Следующий шортс" else "Следующая серия",
                    webUrl = state.webUrl,
                    onRetry = actions::retry,
                    onRefreshLink = actions::refreshLink,
                    onBack = actions::back,
                    onChoose = { openPanel(PlayerPanel.Quality) },
                    onNext = actions::next,
                    onWeb = { state.webUrl?.let(actions::openWebView) },
                    onExternal = if (state.playback != null) actions::openExternal else null,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            val sidePanel = panel?.takeIf { it != PlayerPanel.Layout && !(shortsMode && it == PlayerPanel.Episodes) }
            AnimatedVisibility(
                visible = sidePanel != null,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(200)),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.4f))
                        .pointerInput(Unit) { detectTapGestures { panel = null } },
                )
            }
            AnimatedVisibility(
                visible = sidePanel != null,
                enter = slideInHorizontally(tween(260)) { it } + fadeIn(tween(160)),
                exit = slideOutHorizontally(tween(220)) { it } + fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                PanelContent(
                    panel = sidePanel ?: lastPanel,
                    env = env,
                    state = state,
                    snapshot = snapshot,
                    player = player,
                    settings = settings,
                    actions = actions,
                    onClose = { panel = null },
                    onOpen = ::openPanel,
                    resizeIndex = resizeIndex,
                    onResize = { i ->
                        resizeIndex = i
                        actions.editSettings { it.setResizeMode(i) }
                    },
                )
            }
            // The button editor takes the whole screen: the mock-up of the player has to be seen while editing.
            AnimatedVisibility(
                visible = panel == PlayerPanel.Layout,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(200)),
            ) {
                PlayerLayoutEditor(
                    settings = settings,
                    actions = actions,
                    onBack = layoutReturn?.let { back -> { panel = back } },
                    onClose = { panel = null },
                )
            }
        }
    }
}

/** While the screen is locked every touch only reveals the unlock button. */
@Composable
private fun LockedLayer(unlockVisible: Boolean, onTap: () -> Unit, onUnlock: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }, onDoubleTap = { onTap() }, onLongPress = { onTap() }) },
    ) {
        AnimatedVisibility(
            visible = unlockVisible,
            enter = fadeIn() + scaleIn(initialScale = 0.9f),
            exit = fadeOut() + scaleOut(targetScale = 0.9f),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.94f))
                        .clickable(onClick = onUnlock),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.LockOpen, contentDescription = "Разблокировать", tint = Color(0xFF0B0B0C), modifier = Modifier.size(32.dp))
                }
                Spacer(Modifier.height(12.dp))
                GlassLabel(text = "Экран заблокирован · нажмите на замок", icon = Icons.Rounded.Lock)
            }
        }
    }
}

@Composable
private fun VideoSurface(
    player: Player, resizeMode: Int, subtitleScale: Float, raiseSubtitles: Boolean, onBound: (Player) -> Unit,
) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlayerView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                setKeepContentOnPlayerReset(false)
                subtitleView?.apply {
                    setApplyEmbeddedStyles(true)
                    setStyle(captionStyle(ctx))
                }
                this.player = player
            }
        },
        update = { view ->
            if (view.player !== player) view.player = player
            onBound(player)
            view.resizeMode = resizeMode
            view.subtitleView?.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subtitleScale)
            view.subtitleView?.setBottomPaddingFraction(if (raiseSubtitles) 0.2f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
        },
        onRelease = { it.player = null },
    )
}

private fun captionStyle(context: Context): CaptionStyleCompat {
    val base = runCatching { ResourcesCompat.getFont(context, R.font.manrope) }.getOrNull() ?: Typeface.DEFAULT
    val typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, 650, false) else Typeface.create(base, Typeface.BOLD)
    return CaptionStyleCompat(
        android.graphics.Color.WHITE,
        android.graphics.Color.TRANSPARENT,
        android.graphics.Color.TRANSPARENT,
        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
        android.graphics.Color.BLACK,
        typeface,
    )
}
