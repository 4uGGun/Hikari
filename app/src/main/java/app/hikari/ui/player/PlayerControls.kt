package app.hikari.ui.player

import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.material.icons.rounded.RecordVoiceOver
import app.hikari.player.VideoChoices
import app.hikari.player.VideoVariant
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
import app.hikari.catalog.AniSkip
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Everything a player button needs to draw itself and act. */
internal class ControlEnv(
    val state: PlayerState,
    /** The videos of the episode as «dub × quality». */
    val choices: VideoChoices,
    val snapshot: PlaybackSnapshot,
    val loading: Boolean,
    val settings: AppSettings,
    val resizeLabel: String,
    val muted: Boolean,
    val actions: PlayerActions,
    val shortsMode: Boolean = false,
    val onPlayPause: () -> Unit,
    val onSeekBy: (Long) -> Unit,
    val onResize: () -> Unit,
    val onPanel: (PlayerPanel) -> Unit,
    val onLock: () -> Unit,
    val onMute: () -> Unit,
    val onRotate: () -> Unit,
    val onToggleRemaining: () -> Unit,
) {
    /** The dub and the quality of the video playing now. */
    val playing: VideoVariant?
        get() = state.playback?.let { choices.variantAt(it.hosterIndex, it.videoIndex) }

    /** The text of «Качество» when the source has several dubs: «1080p». */
    val qualityText: String
        get() = state.playback?.mix?.picture?.choice?.quality ?: playing?.let { VideoChoices.qualityLabel(it.height) } ?: "Качество"

    /** The opening, ending or recap playing now, if the source or AniSkip marked it. */
    val chapter: TimeStamp?
        get() = if (state.playback != null) state.chapters.skippableAt(snapshot.position) else null

    /** Buttons that make no sense right now (no tracks to choose, no next episode…) are left out. */
    fun available(control: PlayerControl): Boolean {
        if (shortsMode && control in setOf(
                PlayerControl.Prev, PlayerControl.Next, PlayerControl.NextLabeled, PlayerControl.Episodes,
                PlayerControl.External, PlayerControl.Pip, PlayerControl.Rotate, PlayerControl.Skip,
            )
        ) return false
        return when (control) {
        PlayerControl.Quality -> state.hosters.isNotEmpty()
        // A torrent has no dubs: its slot is the audio track of the release that plays.
        PlayerControl.Dub -> choices.multiDub || (!shortsMode && state.playback != null)
        // The torrent's dubs in files of their own count before they are loaded.
        PlayerControl.Audio -> (!state.torrentSource || state.playback?.mix != null) &&
            (snapshot.tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.sumOf { it.length } > 1 || state.externalAudio.isNotEmpty())
        PlayerControl.Pip -> actions.pipSupported
        PlayerControl.Time -> state.playback != null && snapshot.duration > 0
        PlayerControl.Episodes -> state.playlist.size > 1
        PlayerControl.NextLabeled -> state.hasNext
        PlayerControl.External -> state.playback != null && state.playback.mix == null
        else -> true
        }
    }

    /** What a tap on the button does; the «Ещё» menu runs buttons through it. */
    fun perform(control: PlayerControl) {
        val step = settings.seekStepSec.coerceAtLeast(1) * 1000L
        when (control) {
            PlayerControl.Quality -> onPanel(when {
                choices.multiDub -> PlayerPanel.QualityPick
                else -> PlayerPanel.Quality
            })
            PlayerControl.Dub -> onPanel(when {
                state.torrentSource -> PlayerPanel.Audio
                else -> PlayerPanel.Dub
            })
            PlayerControl.Audio -> onPanel(PlayerPanel.Audio)
            PlayerControl.Subtitles -> onPanel(PlayerPanel.Subtitles)
            PlayerControl.Speed -> onPanel(PlayerPanel.Speed)
            PlayerControl.Pip -> actions.enterPip()
            PlayerControl.Settings -> onPanel(PlayerPanel.Settings)
            PlayerControl.Prev -> actions.prev()
            PlayerControl.Rewind -> onSeekBy(-step)
            PlayerControl.PlayPause -> onPlayPause()
            PlayerControl.Forward -> onSeekBy(step)
            PlayerControl.Next, PlayerControl.NextLabeled -> actions.next()
            PlayerControl.Time -> onToggleRemaining()
            PlayerControl.Skip -> {
                // Inside a marked part the button jumps to its end, else by the fixed step.
                val ch = chapter
                if (ch != null) onSeekBy((ch.end * 1000).toLong() - snapshot.position) else onSeekBy(settings.skipStepSec * 1000L)
            }
            PlayerControl.Resize -> onResize()
            PlayerControl.Episodes -> onPanel(PlayerPanel.Episodes)
            PlayerControl.Lock -> onLock()
            PlayerControl.Mute -> onMute()
            PlayerControl.Rotate -> onRotate()
            PlayerControl.External -> actions.openExternal()
            PlayerControl.More -> onPanel(PlayerPanel.More)
        }
    }

    /** What the button shows right now, for the «Ещё» menu. */
    fun value(control: PlayerControl): String? = when (control) {
        PlayerControl.Quality -> if (choices.multiDub || state.playback?.mix != null) qualityText else state.playback?.video?.videoTitle?.takeIf { it.isNotBlank() }
        PlayerControl.Dub -> state.playback?.mix?.audio?.choice?.label ?: if (state.torrentSource) "Аудиодорожка" else playing?.dub
        PlayerControl.Speed -> speedText(snapshot.speed)
        PlayerControl.Rewind -> "На ${settings.seekStepSec} с назад"
        PlayerControl.Forward -> "На ${settings.seekStepSec} с вперёд"
        PlayerControl.Skip -> chapter?.let { "Пропустить: ${chapterLabel(it).lowercase()}" } ?: "+${settings.skipStepSec} с"
        PlayerControl.Resize -> resizeLabel
        PlayerControl.Mute -> if (muted) "Звук выключен" else null
        PlayerControl.PlayPause -> if (snapshot.playWhenReady) "Сейчас идёт" else "На паузе"
        else -> null
    }
}

@Composable
internal fun Controls(
    env: ControlEnv,
    showCenter: Boolean,
    onSeekTo: (Long) -> Unit,
    onScrubbing: (Boolean) -> Unit,
) {
    val settings = env.settings
    val layout = settings.playerLayout
    val state = env.state
    val snapshot = env.snapshot
    val cutout = WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
    val density = LocalDensity.current
    val scaled = remember(density, settings.controlsScale) {
        Density(density.density * settings.controlsScale.coerceIn(0.6f, 1.6f), density.fontScale)
    }
    fun shown(zone: PlayerZone) = layout.items(zone).filter(env::available)
    val seekStart = shown(PlayerZone.SeekStart)
    val seekEnd = shown(PlayerZone.SeekEnd)
    val bottomStart = shown(PlayerZone.BottomStart)
    val bottomEnd = shown(PlayerZone.BottomEnd)
    val hasAbove = seekStart.isNotEmpty() || seekEnd.isNotEmpty()
    val hasBelow = bottomStart.isNotEmpty() || bottomEnd.isNotEmpty()
    val seekEndScroll = rememberScrollState()
    LaunchedEffect(seekEndScroll.maxValue) { seekEndScroll.scrollTo(seekEndScroll.maxValue) }

    CompositionLocalProvider(LocalDensity provides scaled) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .align(Alignment.TopCenter)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent))),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))),
            )

            // Top bar
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(cutout)
                    .padding(start = 12.dp, end = 16.dp, top = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (settings.showBack) {
                    RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onClick = env.actions::back, size = 44.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (settings.showTitle) {
                        Text(
                            state.animeTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.episodeTitle.isNotBlank()) {
                            Text(
                                state.episodeTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                val top = shown(PlayerZone.Top)
                if (top.isNotEmpty()) {
                    Spacer(Modifier.width(12.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        top.forEach { ControlItem(env, it, center = false) }
                    }
                }
            }

            // Center controls
            if (showCenter) {
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    shown(PlayerZone.Center).forEach { ControlItem(env, it, center = true) }
                }
            }

            // Bottom bar
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 14.dp),
            ) {
                if (!showCenter) return@Column
                // The buttons and track share a bottom anchor, even when the lower row disappears.
                val aboveTrack: @Composable () -> Unit = {
                    if (hasAbove) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Row(
                                Modifier.align(Alignment.CenterStart).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                seekStart.forEach { ControlItem(env, it, center = false) }
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            Row(
                                Modifier.align(Alignment.CenterEnd).horizontalScroll(seekEndScroll),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                seekEnd.forEach { ControlItem(env, it, center = false) }
                            }
                        }
                    }
                }
                if (state.playback != null && settings.showSeekBar) {
                    SeekBar(
                        position = snapshot.position,
                        duration = snapshot.duration,
                        buffered = snapshot.buffered,
                        timestamps = state.chapters,
                        onScrubbing = onScrubbing,
                        onSeek = onSeekTo,
                        aboveTrack = aboveTrack,
                    )
                } else {
                    aboveTrack()
                    if (hasAbove && hasBelow) Spacer(Modifier.height(8.dp))
                }
                if (hasBelow) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            bottomStart.forEach { ControlItem(env, it, center = false) }
                        }
                        Spacer(Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            bottomEnd.forEach { ControlItem(env, it, center = false) }
                        }
                    }
                }
            }
        }
    }
}

/** One button of the player; in the center zone the icons are bigger and play/pause is the white circle. */
@Composable
private fun ControlItem(env: ControlEnv, control: PlayerControl, center: Boolean) {
    val state = env.state
    val snapshot = env.snapshot
    val step = env.settings.seekStepSec
    @Composable
    fun Icon(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true, big: Boolean = false) {
        if (center) {
            RoundButton(icon, label, onClick = onClick, enabled = enabled, size = if (big) 56.dp else 48.dp, iconSize = if (big) 30.dp else 24.dp, filled = false)
        } else {
            RoundButton(icon, label, onClick = onClick, enabled = enabled)
        }
    }
    if (control.labeled && env.settings.playerLayout.isIconOnly(control)) {
        if (control == PlayerControl.Dub && state.torrentSource) {
            Icon(Icons.Rounded.Audiotrack, "Аудиодорожка", { env.perform(control) })
        } else {
            Icon(control.icon(), control.title, { env.perform(control) })
        }
        return
    }
    when (control) {
        PlayerControl.Quality -> {
            val video = state.playback?.video
            GlassChip(
                // Several dubs: this button is only the quality, «Озвучка» is next to it.
                text = if (env.choices.multiDub || state.playback?.mix != null) env.qualityText else video?.videoTitle?.takeIf { it.isNotBlank() }?.let { shorten(it, 18) } ?: "Видео",
                icon = Icons.Rounded.Hd,
                onClick = { env.perform(PlayerControl.Quality) },
            )
        }
        PlayerControl.Dub -> if (state.playback?.mix != null) {
            GlassChip(shorten(state.playback.mix.audio.choice.label, 16), Icons.Rounded.RecordVoiceOver) { env.perform(control) }
        } else if (state.torrentSource) {
            GlassChip(text = "Аудиодорожка", icon = Icons.Rounded.Audiotrack, onClick = { env.onPanel(PlayerPanel.Audio) })
        } else {
            GlassChip(
                text = env.playing?.dub?.takeIf { it.isNotBlank() }?.let { shorten(it, 16) } ?: "Озвучка",
                icon = Icons.Rounded.RecordVoiceOver,
                onClick = { env.onPanel(PlayerPanel.Dub) },
            )
        }
        PlayerControl.Audio -> Icon(Icons.Rounded.Audiotrack, "Аудиодорожка", { env.onPanel(PlayerPanel.Audio) })
        PlayerControl.Subtitles -> Icon(Icons.Rounded.Subtitles, "Субтитры", { env.onPanel(PlayerPanel.Subtitles) })
        PlayerControl.Speed -> GlassChip(text = speedText(snapshot.speed), icon = Icons.Rounded.Speed, onClick = { env.onPanel(PlayerPanel.Speed) })
        PlayerControl.Pip -> Icon(Icons.Rounded.PictureInPictureAlt, "Картинка в картинке", env.actions::enterPip)
        PlayerControl.Settings -> Icon(Icons.Rounded.Tune, "Настройки плеера", { env.onPanel(PlayerPanel.Settings) })
        PlayerControl.Prev -> Icon(Icons.Rounded.SkipPrevious, "Предыдущая серия", env.actions::prev, enabled = state.hasPrev)
        PlayerControl.Rewind -> SeekButton(step, forward = false, "Назад на $step с", center) { env.onSeekBy(-step * 1000L) }
        PlayerControl.Forward -> SeekButton(step, forward = true, "Вперёд на $step с", center) { env.onSeekBy(step * 1000L) }
        PlayerControl.Next -> Icon(Icons.Rounded.SkipNext, "Следующая серия", env.actions::next, enabled = state.hasNext)
        PlayerControl.PlayPause -> {
            val icon = when {
                snapshot.ended -> Icons.Rounded.Replay
                snapshot.playWhenReady -> Icons.Rounded.Pause
                else -> Icons.Rounded.PlayArrow
            }
            val label = if (snapshot.playWhenReady) "Пауза" else "Смотреть"
            if (center) {
                Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
                    if (!env.loading) {
                        Box(
                            Modifier
                                .size(80.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.94f))
                                .clickable(onClick = env.onPlayPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            androidx.compose.material3.Icon(icon, contentDescription = label, tint = Color(0xFF0B0B0C), modifier = Modifier.size(42.dp))
                        }
                    }
                }
            } else {
                RoundButton(icon, label, onClick = env.onPlayPause)
            }
        }
        PlayerControl.Time -> {
            val text = if (env.settings.showRemaining) {
                "−${formatTime((snapshot.duration - snapshot.position).coerceAtLeast(0))}"
            } else {
                "${formatTime(snapshot.position)} / ${formatTime(snapshot.duration)}"
            }
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClickLabel = "Переключить время", onClick = env.onToggleRemaining)
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            )
        }
        PlayerControl.Skip -> GlassChip(
            text = env.chapter?.let(::chapterLabel) ?: "+${env.settings.skipStepSec} с",
            icon = Icons.Rounded.FastForward,
            onClick = { env.perform(PlayerControl.Skip) },
        )
        PlayerControl.Resize -> GlassChip(text = env.resizeLabel, icon = Icons.Rounded.AspectRatio, onClick = env.onResize)
        PlayerControl.Episodes -> GlassChip(text = "Серии", icon = Icons.AutoMirrored.Rounded.PlaylistPlay, onClick = { env.onPanel(PlayerPanel.Episodes) })
        PlayerControl.NextLabeled -> GlassChip(text = "Следующая", icon = Icons.Rounded.SkipNext, onClick = env.actions::next)
        PlayerControl.Lock -> Icon(Icons.Rounded.Lock, "Заблокировать экран", env.onLock)
        PlayerControl.Mute -> Icon(if (env.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (env.muted) "Включить звук" else "Выключить звук", env.onMute)
        PlayerControl.Rotate -> Icon(Icons.Rounded.ScreenRotation, "Перевернуть экран", env.onRotate)
        PlayerControl.External -> Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Открыть в другом плеере", env.actions::openExternal)
        PlayerControl.More -> Icon(Icons.Rounded.MoreHoriz, "Ещё", { env.onPanel(PlayerPanel.More) })
    }
}

internal fun replayIcon(step: Int): ImageVector = when (step) {
    5 -> Icons.Rounded.Replay5
    10 -> Icons.Rounded.Replay10
    30 -> Icons.Rounded.Replay30
    else -> Icons.Rounded.FastRewind
}

internal fun forwardIcon(step: Int): ImageVector = when (step) {
    5 -> Icons.Rounded.Forward5
    10 -> Icons.Rounded.Forward10
    30 -> Icons.Rounded.Forward30
    else -> Icons.Rounded.FastForward
}

/** «Назад» / «Вперёд» showing their step; round glass button outside the center, a bare big icon in it. */
@Composable
private fun SeekButton(step: Int, forward: Boolean, label: String, center: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(if (center) 56.dp else 42.dp)
            .clip(CircleShape)
            .then(if (center) Modifier else Modifier.background(GlassFill))
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { SeekStepIcon(step, forward, if (center) 30.dp else 22.dp, Color.White) }
}

/**
 * The circular arrow of «Назад» / «Вперёд» with the step inside, like the Material «10» icons but for any number of
 * seconds. Steps that have a ready icon use it.
 */
@Composable
internal fun SeekStepIcon(step: Int, forward: Boolean, size: Dp, tint: Color) {
    if (step == 5 || step == 10 || step == 30) {
        Icon(if (forward) forwardIcon(step) else replayIcon(step), contentDescription = null, tint = tint, modifier = Modifier.size(size))
        return
    }
    val density = LocalDensity.current
    val digits = step.toString().length
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Rounded.Replay,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.fillMaxSize().graphicsLayer { if (forward) scaleX = -1f },
        )
        Text(
            step.toString(),
            color = tint,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = with(density) { (size * if (digits >= 3) 0.24f else 0.3f).toSp() },
                lineHeight = with(density) { (size * 0.3f).toSp() },
            ),
            modifier = Modifier.padding(top = size * 0.12f),
        )
    }
}

internal fun speedText(speed: Float): String =
    (if (speed % 1f == 0f) speed.toInt().toString() else "%.2f".format(java.util.Locale.US, speed).trimEnd('0').trimEnd('.')) + "×"

private fun shorten(text: String, max: Int): String = if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"

@Composable
private fun SeekBar(
    position: Long,
    duration: Long,
    buffered: Long,
    timestamps: List<TimeStamp>,
    onScrubbing: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    aboveTrack: @Composable () -> Unit,
) {
    val colors = Hikari.colors
    var scrub by remember { mutableStateOf<Float?>(null) }
    val enabled = duration > 0
    val fraction = scrub ?: if (enabled) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (enabled) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val thick by animateDpAsState(if (scrub != null) 7.dp else 4.dp, label = "track")
    val thumb by animateDpAsState(if (scrub != null) 10.dp else 7.dp, label = "thumb")

    Column(Modifier.fillMaxWidth()) {
        val currentScrub = scrub
        // Float the scrub preview above the whole row. It must not reserve space or move the track.
        if (currentScrub != null && enabled) BoxWithConstraints(
            Modifier.fillMaxWidth().height(0.dp).wrapContentHeight(Alignment.Bottom, unbounded = true),
        ) {
            val bubbleWidth = minOf(76.dp, maxWidth)
            val x = maxWidth * currentScrub - bubbleWidth / 2
            Text(
                formatTime((currentScrub * duration).toLong()),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier
                    .offset { IntOffset(x.coerceIn(0.dp, maxWidth - bubbleWidth).roundToPx(), 0) }
                    .width(bubbleWidth)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(vertical = 4.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        aboveTrack()
        Canvas(
            Modifier
                .padding(top = 4.dp)
                .fillMaxWidth()
                .height(28.dp)
                .semantics {
                    contentDescription = "Позиция воспроизведения"
                    if (enabled) {
                        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                        setProgress { value ->
                            if (!value.isFinite()) return@setProgress false
                            onSeek((value.coerceIn(0f, 1f) * duration).toLong())
                            true
                        }
                    }
                }
                .pointerInput(duration) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        onSeek(((offset.x / size.width).coerceIn(0f, 1f) * duration).toLong())
                    }
                }
                .pointerInput(duration) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            scrub = (offset.x / size.width).coerceIn(0f, 1f)
                            onScrubbing(true)
                        },
                        onDragEnd = {
                            scrub?.let { onSeek((it * duration).toLong()) }
                            scrub = null
                            onScrubbing(false)
                        },
                        onDragCancel = {
                            scrub = null
                            onScrubbing(false)
                        },
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            scrub = ((scrub ?: 0f) + dx / size.width).coerceIn(0f, 1f)
                        },
                    )
                },
        ) {
            val h = thick.toPx()
            val cy = size.height / 2
            val radius = CornerRadius(h / 2, h / 2)
            drawRoundRect(Color.White.copy(alpha = 0.22f), Offset(0f, cy - h / 2), Size(size.width, h), radius)
            if (bufferedFraction > 0f) {
                drawRoundRect(Color.White.copy(alpha = 0.38f), Offset(0f, cy - h / 2), Size(size.width * bufferedFraction, h), radius)
            }
            if (enabled) {
                timestamps.filter { it.type != ChapterType.Other }.forEach { t ->
                    val start = (t.start * 1000 / duration).toFloat().coerceIn(0f, 1f)
                    val end = (t.end * 1000 / duration).toFloat().coerceIn(0f, 1f)
                    if (end > start) {
                        drawRoundRect(
                            Color(0xFFFFD166).copy(alpha = 0.55f),
                            Offset(size.width * start, cy - h / 2),
                            Size(size.width * (end - start), h),
                            radius,
                        )
                    }
                }
            }
            val brush = androidx.compose.ui.graphics.SolidColor(colors.accent)
            if (fraction > 0f) {
                drawRoundRect(brush, Offset(0f, cy - h / 2), Size(size.width * fraction, h), radius)
            }
            val r = thumb.toPx()
            val x = size.width * fraction
            drawCircle(colors.accent.copy(alpha = 0.35f), r * 1.7f, Offset(x, cy))
            drawCircle(Color.White, r, Offset(x, cy))
        }
    }
}

/** The opening, ending or recap at [positionMs], if one is marked; its last second is left alone. */
internal fun List<TimeStamp>.skippableAt(positionMs: Long): TimeStamp? {
    val sec = positionMs / 1000.0
    return firstOrNull { it.type != ChapterType.Other && sec >= it.start && sec < it.end - 1 }
}

/** Short name of a marked part for the «Пропустить» button. */
internal fun chapterLabel(stamp: TimeStamp): String =
    if (stamp.type == ChapterType.Other) stamp.name.ifBlank { "Фрагмент" } else AniSkip.chapterName(stamp.type)

@Composable
internal fun ErrorCard(
    message: String,
    primaryRecovery: PlayerRecovery,
    hasVideos: Boolean,
    hasNext: Boolean,
    webUrl: String?,
    onRetry: () -> Unit,
    onRefreshLink: () -> Unit,
    onBack: () -> Unit,
    onChoose: () -> Unit,
    onNext: () -> Unit,
    onWeb: () -> Unit,
    modifier: Modifier = Modifier,
    onExternal: (() -> Unit)? = null,
    nextLabel: String = "Следующая серия",
) {
    Column(
        modifier
            .widthIn(max = 600.dp)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .clip(RoundedCornerShape(corner(28)))
            .background(PlayerPanelBackground)
            .border(1.dp, GlassStroke, RoundedCornerShape(corner(28)))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(12.dp))
        Text("Не получилось воспроизвести", style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.72f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val recovery = buildList {
                add(primaryRecovery)
                if (primaryRecovery != PlayerRecovery.RefreshLink && primaryRecovery != PlayerRecovery.Retry) {
                    add(PlayerRecovery.Retry)
                }
                if (hasVideos && primaryRecovery != PlayerRecovery.ChooseVideo) add(PlayerRecovery.ChooseVideo)
            }
            recovery.forEach { action ->
                val primary = action == primaryRecovery
                when (action) {
                    PlayerRecovery.Retry -> ActionChip("Повторить", Icons.Rounded.Refresh, primary = primary, onClick = onRetry)
                    PlayerRecovery.RefreshLink -> ActionChip("Обновить ссылку", Icons.Rounded.Refresh, primary = primary, onClick = onRefreshLink)
                    PlayerRecovery.Back -> ActionChip("Назад", Icons.AutoMirrored.Rounded.ArrowBack, primary = primary, onClick = onBack)
                    PlayerRecovery.ChooseVideo -> ActionChip("Другое видео", Icons.Rounded.VideoSettings, primary = primary, onClick = onChoose)
                }
            }
            if (onExternal != null) ActionChip("Другой плеер", Icons.AutoMirrored.Rounded.OpenInNew, onClick = onExternal)
            if (webUrl != null) ActionChip("В браузере", Icons.Rounded.Public, onClick = onWeb)
            if (hasNext) ActionChip(nextLabel, Icons.Rounded.SkipNext, onClick = onNext)
        }
    }
}

@Composable
internal fun ActionChip(text: String, icon: ImageVector, onClick: () -> Unit, primary: Boolean = false) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(if (primary) Color.White else GlassFill)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (primary) Color(0xFF0B0B0C) else Color.White
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint)
    }
}

/** How long «Следующая серия через N» counts down. */
internal const val NEXT_UP_MS = 5_000

/**
 * What the countdown to the next episode is about; null — there is none. It runs with autoplay on and a next
 * episode there, once the ending starts ([endingStartSec]) or, without its mark, when the video is over ([ended]).
 */
internal fun nextUpKey(autoplay: Boolean, hasNext: Boolean, episodeId: Long?, endingStartSec: Double?, ended: Boolean): String? {
    if (!autoplay || !hasNext || episodeId == null) return null
    return when {
        ended -> "end:" + episodeId
        endingStartSec != null -> "ed:" + episodeId + ":" + endingStartSec
        else -> null
    }
}

/** Whole seconds left: never 0 while it still counts. */
internal fun nextUpSeconds(leftMs: Int): Int = (leftMs.coerceAtLeast(0) + 999) / 1000

