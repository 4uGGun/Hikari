package app.hikari.ui.player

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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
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
import app.hikari.ui.theme.corner
import app.hikari.util.episodeNumberText
import app.hikari.util.formatTime
import app.hikari.util.languageName
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private data class SeekFeedback(val forward: Boolean, val seconds: Long, val tick: Int)

private const val HintFadeMs = 350

private class LastShown<T : Any> {
    var value: T? = null
}

/** [value], or the last non-null value while [value] is null — so a fading hint keeps its look. */
@Composable
private fun <T : Any> rememberLastShown(value: T?): T? {
    val last = remember { LastShown<T>() }
    SideEffect { if (value != null) last.value = value }
    return value ?: last.value
}
private data class LevelFeedback(val brightness: Boolean, val level: Float)
private data class SwipeFeedback(val target: Long, val delta: Long, val duration: Long)

@Composable
internal fun GestureLayer(
    modifier: Modifier,
    settings: AppSettings,
    actions: PlayerActions,
    position: () -> Long,
    duration: () -> Long,
    onTap: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onResize: () -> Unit,
    onBoost: (Boolean) -> Unit,
    onShortsSwipe: ((next: Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val scope = rememberCoroutineScope()
    var seek by remember { mutableStateOf<SeekFeedback?>(null) }
    var level by remember { mutableStateOf<LevelFeedback?>(null) }
    var levelTick by remember { mutableIntStateOf(0) }
    var swipe by remember { mutableStateOf<SwipeFeedback?>(null) }

    val seekStepMs = settings.seekStepSec.coerceAtLeast(1) * 1000L
    val holdSpeed = settings.holdSpeed
    val sides = settings.doubleTapSides
    val center = settings.doubleTapCenter
    val brightnessOn = settings.gestureBrightness
    val volumeOn = settings.gestureVolume
    val swapped = settings.swapLevelSides
    val swipeOn = settings.swipeSeek
    val swipeRangeMs = settings.swipeSeekRangeSec.coerceAtLeast(10) * 1000L
    val shortsSwipeThreshold = with(LocalDensity.current) { 72.dp.toPx() }

    LaunchedEffect(seek?.tick) {
        if (seek != null) {
            delay(750)
            seek = null
        }
    }
    LaunchedEffect(levelTick) {
        if (level != null) {
            delay(900)
            level = null
        }
    }

    Box(
        modifier
            .pointerInput(seekStepMs, holdSpeed, sides, center) {
                var boosting = false
                val doubleTap = sides != TapAction.None || center != TapAction.None
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = if (!doubleTap) null else { offset ->
                        val third = size.width / 3f
                        val onSide = offset.x < third || offset.x > third * 2
                        when (if (onSide) sides else center) {
                            TapAction.Seek -> {
                                val forward = offset.x > size.width / 2f
                                onSeekBy(if (forward) seekStepMs else -seekStepMs)
                                val prev = seek
                                val seconds = seekStepMs / 1000 + if (prev != null && prev.forward == forward) prev.seconds else 0
                                seek = SeekFeedback(forward, seconds, (prev?.tick ?: 0) + 1)
                            }
                            TapAction.PlayPause -> onTogglePlay()
                            TapAction.Resize -> onResize()
                            TapAction.None -> onTap()
                        }
                    },
                    onLongPress = { },
                    onPress = {
                        val job = if (holdSpeed <= 0f) null else scope.launch {
                            delay(600)
                            boosting = true
                            onBoost(true)
                        }
                        tryAwaitRelease()
                        job?.cancel()
                        if (boosting) {
                            boosting = false
                            onBoost(false)
                        }
                    },
                )
            }
            .pointerInput(brightnessOn, volumeOn, swapped, onShortsSwipe, shortsSwipeThreshold) {
                if (onShortsSwipe != null) {
                    var total = 0f
                    var active = false
                    detectAxisDrag(
                        axis = DragAxis.Vertical,
                        dominance = 1.15f,
                        onStart = { offset ->
                            active = offset.x > size.width * 0.06f && offset.x < size.width * 0.94f &&
                                offset.y > size.height * 0.06f && offset.y < size.height * 0.94f
                            total = 0f
                            active
                        },
                        onDrag = { _, dy -> if (active) total += dy },
                        onEnd = {
                            if (active && kotlin.math.abs(total) >= shortsSwipeThreshold) onShortsSwipe(total < 0)
                            active = false
                        },
                        onCancel = { active = false },
                    )
                    return@pointerInput
                }
                if (!brightnessOn && !volumeOn) return@pointerInput
                var brightness = false
                var value = 0f
                var active = false
                detectAxisDrag(
                    axis = DragAxis.Vertical,
                    dominance = 1f,
                    onStart = { offset ->
                        val left = offset.x < size.width / 2f
                        brightness = left != swapped
                        active = offset.y > size.height * 0.08f && offset.y < size.height * 0.92f &&
                            (if (brightness) brightnessOn else volumeOn)
                        value = if (brightness) {
                            actions.brightness.takeIf { it >= 0f } ?: systemBrightness(context)
                        } else {
                            audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                                audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        }
                        active
                    },
                    onDrag = { _, dy ->
                        if (active) {
                            value = (value - dy / (size.height * 0.75f)).coerceIn(0f, 1f)
                            if (brightness) {
                                actions.brightness = value.coerceAtLeast(0.01f)
                            } else {
                                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value * max).roundToInt(), 0) }
                            }
                            level = LevelFeedback(brightness, value)
                            levelTick++
                        }
                    },
                )
            }
            .pointerInput(swipeOn, swipeRangeMs) {
                if (!swipeOn) return@pointerInput
                var start = 0L
                var target = 0L
                var total = 0f
                var active = false
                detectAxisDrag(
                    axis = DragAxis.Horizontal,
                    dominance = 2f,
                    onStart = { offset ->
                        // The very edges belong to the system back gesture and the status/navigation bars.
                        active = duration() > 0 &&
                            offset.x > size.width * 0.04f && offset.x < size.width * 0.96f &&
                            offset.y > size.height * 0.08f && offset.y < size.height * 0.92f
                        start = position()
                        target = start
                        total = 0f
                        active
                    },
                    onDrag = { _, dx ->
                        if (active) {
                            total += dx
                            val d = duration()
                            target = (start + (total / size.width * swipeRangeMs).toLong()).coerceIn(0, d)
                            swipe = SwipeFeedback(target, target - start, d)
                        }
                    },
                    onEnd = {
                        if (active && target != start) onSeekTo(target)
                        active = false
                        swipe = null
                    },
                    onCancel = {
                        active = false
                        swipe = null
                    },
                )
            },
    ) {
        // While a hint fades out its state is already null: keep drawing the last value,
        // otherwise the hint changes its text and jumps to the other side mid-fade.
        val s = seek
        val lastSeek = rememberLastShown(s)
        AnimatedVisibility(
            visible = s != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(HintFadeMs)),
            modifier = Modifier.align(if (lastSeek?.forward == true) Alignment.CenterEnd else Alignment.CenterStart),
        ) {
            val shown = lastSeek ?: return@AnimatedVisibility
            Column(
                Modifier
                    .padding(horizontal = 56.dp)
                    .size(120.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    if (shown.forward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
                Text(
                    "${if (shown.forward) "+" else "−"}${shown.seconds} с",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
            }
        }
        val l = level
        val lastLevel = rememberLastShown(l)
        AnimatedVisibility(
            visible = l != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(HintFadeMs)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 28.dp),
        ) {
            val shown = lastLevel ?: return@AnimatedVisibility
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, GlassStroke, CircleShape)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    when {
                        shown.brightness -> Icons.Rounded.BrightnessMedium
                        shown.level <= 0.001f -> Icons.AutoMirrored.Rounded.VolumeOff
                        else -> Icons.AutoMirrored.Rounded.VolumeUp
                    },
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                ProgressLine(shown.level, Modifier.width(150.dp), height = 5.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    "${(shown.level * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.widthIn(min = 40.dp),
                )
            }
        }
        val w = swipe
        val lastSwipe = rememberLastShown(w)
        AnimatedVisibility(
            visible = w != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(HintFadeMs)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 28.dp),
        ) {
            val shown = lastSwipe ?: return@AnimatedVisibility
            SwipeSeekLabel(shown)
        }
    }
}

@Composable
private fun SwipeSeekLabel(shown: SwipeFeedback) {
    Column(
        Modifier
            .clip(RoundedCornerShape(corner(22)))
            .background(Color.Black.copy(alpha = 0.6f))
            .border(1.dp, GlassStroke, RoundedCornerShape(corner(22)))
            .padding(horizontal = 22.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (shown.delta >= 0) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                (if (shown.delta >= 0) "+" else "−") + formatTime(kotlin.math.abs(shown.delta)),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
        Text(
            "${formatTime(shown.target)} / ${formatTime(shown.duration)}",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.72f),
        )
        Spacer(Modifier.height(8.dp))
        ProgressLine(if (shown.duration > 0) shown.target.toFloat() / shown.duration else 0f, Modifier.width(160.dp), height = 4.dp)
    }
}

private enum class DragAxis { Horizontal, Vertical }

/**
 * A drag locked to one axis. Once the finger passes touch slop, the gesture starts only if the movement
 * along [axis] is at least [dominance] times the movement across it; otherwise the whole gesture is ignored,
 * so a mostly vertical swipe never turns into a horizontal one. [onStart] gets the point where the finger
 * went down (not where slop was crossed), so edge checks see swipes coming from the system bars.
 * Return false from [onStart] to skip the gesture.
 */
private suspend fun PointerInputScope.detectAxisDrag(
    axis: DragAxis,
    dominance: Float,
    onStart: (Offset) -> Boolean,
    onDrag: (PointerInputChange, Float) -> Unit,
    onEnd: () -> Unit = {},
    onCancel: () -> Unit = {},
) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var total = Offset.Zero
        var crossed: PointerInputChange
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            total += change.positionChange()
            if (total.getDistance() >= slop) {
                crossed = change
                break
            }
        }
        val along = if (axis == DragAxis.Horizontal) total.x else total.y
        val across = if (axis == DragAxis.Horizontal) total.y else total.x
        if (abs(along) < abs(across) * dominance) return@awaitEachGesture
        if (!onStart(down.position)) return@awaitEachGesture
        crossed.consume()
        onDrag(crossed, along)
        val ended = drag(down.id) { change ->
            val d = change.positionChange()
            change.consume()
            onDrag(change, if (axis == DragAxis.Horizontal) d.x else d.y)
        }
        if (ended) onEnd() else onCancel()
    }
}

private fun systemBrightness(context: Context): Float =
    runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }
        .getOrDefault(0.5f)
        .coerceIn(0f, 1f)
