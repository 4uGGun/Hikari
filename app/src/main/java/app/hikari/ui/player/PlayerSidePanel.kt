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
import app.hikari.data.named
import app.hikari.data.PlayerZone
import app.hikari.data.TapAction
import app.hikari.R
import app.hikari.data.AppSettings
import app.hikari.player.externalAudio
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
import kotlin.math.roundToInt

@Composable
internal fun PanelContent(
    panel: PlayerPanel,
    env: ControlEnv,
    state: PlayerState,
    snapshot: PlaybackSnapshot,
    player: Player,
    settings: AppSettings,
    actions: PlayerActions,
    onClose: () -> Unit,
    onOpen: (PlayerPanel) -> Unit = {},
    resizeIndex: Int = 0,
    onResize: (Int) -> Unit = {},
) {
    var sourceReturn by remember { mutableStateOf<PlayerPanel?>(null) }
    val navigate: (PlayerPanel) -> Unit = { next ->
        if (next == PlayerPanel.OtherDub || next == PlayerPanel.OtherQuality) sourceReturn = panel
        onOpen(next)
    }
    when (panel) {
        PlayerPanel.Quality -> {
            LaunchedEffect(Unit) { actions.loadAllHosters() }
            SidePanel(if (state.torrentSource) "Раздачи" else panel.title, onClose) {
                otherSourceLink(env, audio = false, navigate, onClose)
                if (state.hosters.isEmpty()) {
                    item { PanelHint(if (state.status != null) "Источник ещё ищет видео…" else "Видео не найдены") }
                }
                if (state.hosters.size == 1 && state.hosters[0].videos?.isEmpty() == true) {
                    item { PanelHint("Сервер не вернул ни одного видео") }
                }
                state.hosters.forEachIndexed { h, hoster ->
                    item(key = "h$h") {
                        HosterHeader(hoster, onRetry = { actions.loadHoster(h) })
                    }
                    // Torrents with the most seeders first; the rest in the source's order.
                    val order = hoster.videos?.indices?.sortedByDescending { v ->
                        hoster.videos[v].videoUrl.let { url -> state.torrentMeta[url]?.seeders ?: if (url in state.torrentMeta) -1 else Int.MAX_VALUE }
                    }.orEmpty().let { sorted -> if (hoster.videos.orEmpty().none { it.videoUrl in state.torrentMeta }) hoster.videos?.indices?.toList().orEmpty() else sorted }
                    order.forEach { v ->
                        val video = hoster.videos!![v]
                        val torrent = state.torrentMeta[video.videoUrl]
                        val pb = state.playback
                        val selected = pb?.mix?.picture?.choice?.let { it.sourceId == state.sourceId && it.video == video }
                            ?: (pb != null && pb.hosterIndex == h && pb.videoIndex == v)
                        if (torrent != null) {
                            item(key = "v$h-$v") {
                                TorrentOptionRow(
                                    meta = torrent,
                                    fallbackTitle = video.videoTitle.ifBlank { "Видео ${v + 1}" },
                                    selected = selected,
                                    onClick = {
                                        actions.selectVideo(h, v)
                                        onClose()
                                    },
                                )
                            }
                            return@forEach
                        }
                        item(key = "v$h-$v") {
                            OptionRow(
                                title = video.videoTitle.ifBlank { "Видео ${v + 1}" },
                                subtitle = listOfNotNull(
                                    video.resolution?.let { "${it}p" }?.takeIf { it !in video.videoTitle },
                                    "субтитры".takeIf { video.subtitleTracks.isNotEmpty() },
                                    "${video.audioTracks.size} аудио".takeIf { video.audioTracks.isNotEmpty() },
                                ).joinToString(" · ").ifBlank { null },
                                selected = selected,
                                onClick = {
                                    actions.selectVideo(h, v)
                                    onClose()
                                },
                            )
                        }
                    }
                }
                if (state.playback != null && state.playback.mix == null) {
                    item(key = "external") {
                        Spacer(Modifier.height(10.dp))
                        OptionRow(
                            title = "Открыть в другом плеере",
                            subtitle = "MX Player, VLC и другие",
                            selected = false,
                            onClick = {
                                onClose()
                                actions.openExternal()
                            },
                        )
                    }
                }
            }
        }
        PlayerPanel.OtherDub, PlayerPanel.OtherQuality -> {
            val audio = panel == PlayerPanel.OtherDub
            OtherSourcePanel(
                state, actions, audio,
                onBack = { onOpen(sourceReturn ?: if (audio) PlayerPanel.Dub else PlayerPanel.Quality) },
                onClose = onClose,
            )
        }
        PlayerPanel.QualityPick -> QualityPickPanel(env, actions, onClose, navigate)
        PlayerPanel.Dub -> DubPanel(env, actions, onClose, navigate)
        PlayerPanel.Subtitles -> {
            val groups = snapshot.tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            SidePanel(panel.title, onClose) {
                item {
                    OptionRow(
                        title = "Выключены",
                        selected = groups.none { it.isSelected },
                        onClick = { selectTrack(player, C.TRACK_TYPE_TEXT, null, 0) },
                    )
                }
                if (groups.isEmpty()) {
                    item { PanelHint("В этом видео нет субтитров") }
                }
                trackOptions(groups, player, C.TRACK_TYPE_TEXT, "Субтитры")
                item {
                    Spacer(Modifier.height(12.dp))
                    SubtitleScaleRow(settings.subtitleScale, actions::setSubtitleScale)
                }
            }
        }
        PlayerPanel.Audio -> {
            val soundPlayer = actions.separateAudio ?: player
            val groups = snapshot.tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            // Tracks that came in a file of their own (the dubs of a torrent, an extension's tracks) carry the mark
            // ExternalAudioSource put on them and name themselves; the rest are the video's own.
            val merged = (state.playback?.mix?.audio?.video ?: state.playback?.video)?.audioTracks.orEmpty()
            val dubs = if (state.playback?.mix?.audio?.choice?.original == false) emptyList() else state.externalAudio
            // The video's own tracks. While it opens again with another dub they are not known for a moment: the ones it
            // had stay listed (to be chosen once it is open), not to vanish and come back.
            val own = groups.filter { it.getTrackFormat(0).externalAudio == null }
            var ownBefore by remember(state.playback?.video?.videoUrl) { mutableStateOf<List<Tracks.Group>>(emptyList()) }
            LaunchedEffect(own) { if (own.isNotEmpty()) ownBefore = own }
            val reopening = groups.isEmpty() && ownBefore.isNotEmpty()
            SidePanel(panel.title, onClose) {
                otherSourceLink(env, audio = true, navigate, onClose)
                if (dubs.isEmpty()) {
                    if (groups.isEmpty()) item { PanelHint("Нет дополнительных дорожек") }
                    trackOptions(groups, soundPlayer, C.TRACK_TYPE_AUDIO, "Дорожка",
                        onBeforePick = actions::beforeAudioTrackChange)
                    return@SidePanel
                }
                trackOptions(if (reopening) ownBefore else own, soundPlayer, C.TRACK_TYPE_AUDIO, "Дорожка",
                    active = !reopening, onBeforePick = actions::beforeAudioTrackChange) {
                    actions.keepOwnAudio()
                }
                // The torrent's dubs in files of their own, in their places: loaded one (chosen), loading, or to load.
                dubs.forEachIndexed { i, dub ->
                    // A file's tracks say which file they came from, whatever the player numbered them.
                    val merging = merged.any { it.url == dub.url }
                    val group = groups.firstOrNull { it.getTrackFormat(0).externalAudio?.url == dub.url }
                    val title = dub.lang.ifBlank { "Внешняя дорожка ${i + 1}" }
                    item(key = "external-audio-$i") {
                        when {
                            group != null -> OptionRow(
                                title = title,
                                subtitle = trackDetails(group.getTrackFormat(0), C.TRACK_TYPE_AUDIO, named = true),
                                selected = group.isTrackSelected(0),
                                enabled = group.isTrackSupported(0),
                                onClick = {
                                    if (!group.isTrackSelected(0)) actions.beforeAudioTrackChange()
                                    selectTrack(soundPlayer, C.TRACK_TYPE_AUDIO, group, 0)
                                },
                            )
                            merging -> OptionRow(title = title, subtitle = "Загружается…", selected = true, onClick = {})
                            else -> OptionRow(
                                title = title,
                                subtitle = "Загрузится при выборе",
                                selected = false,
                                onClick = {
                                    actions.chooseExternalAudio(dub)
                                    onClose()
                                },
                            )
                        }
                    }
                }
            }
        }
        PlayerPanel.Speed -> {
            SidePanel(panel.title, onClose) {
                item {
                    FlowRow(
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Speeds.forEach { s ->
                            val selected = kotlin.math.abs(snapshot.speed - s) < 0.01f
                            Box(
                                Modifier
                                    .size(width = 92.dp, height = 48.dp)
                                    .clip(RoundedCornerShape(corner(16)))
                                    .background(if (selected) Color.White else GlassFill)
                                    .clickable { player.setPlaybackSpeed(s) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(speedText(s), style = MaterialTheme.typography.titleSmall, color = if (selected) Color(0xFF0B0B0C) else Color.White)
                            }
                        }
                    }
                }
                item(key = "default") {
                    val isDefault = kotlin.math.abs(snapshot.speed - settings.defaultSpeed) < 0.01f
                    Spacer(Modifier.height(6.dp))
                    OptionRow(
                        title = if (isDefault) "Скорость по умолчанию" else "Сделать ${speedText(snapshot.speed)} скоростью по умолчанию",
                        subtitle = if (isDefault) "Новые серии начинаются с ${speedText(settings.defaultSpeed)}" else "Сейчас по умолчанию ${speedText(settings.defaultSpeed)}",
                        selected = isDefault,
                        enabled = true,
                        onClick = { if (!isDefault) actions.editSettings { it.setDefaultSpeed(snapshot.speed) } },
                    )
                }
                item {
                    PanelHint(
                        if (settings.holdSpeed > 0f) "Совет: зажмите экран, чтобы временно ускорить видео до ${speedText(settings.holdSpeed)}"
                        else "Ускорение удержанием выключено — его можно включить в настройках плеера",
                    )
                }
            }
        }
        PlayerPanel.Settings -> {
            SidePanel(panel.title, onClose) {
                playerSettings(settings, actions, resizeIndex, onResize, onOpenLayout = { onOpen(PlayerPanel.Layout) }, skip = state.skip)
            }
        }
        // Drawn by PlayerScreen over the whole screen.
        PlayerPanel.Layout -> Unit
        PlayerPanel.More -> {
            val overflow = settings.playerLayout.overflow
            SidePanel(panel.title, onClose) {
                if (overflow.isEmpty()) {
                    item { PanelHint("Все кнопки уже на экране. Лишние можно убрать сюда в «Настроить кнопки».") }
                }
                overflow.forEach { c ->
                    item(key = c.key) {
                        val available = env.available(c)
                        MoreRow(
                            control = c,
                            subtitle = if (available) env.value(c) else (c.hint ?: "Сейчас недоступно"),
                            enabled = available,
                            onClick = {
                                // Buttons that open a panel replace this one, the rest close it.
                                onClose()
                                env.perform(c)
                            },
                        )
                    }
                }
                item(key = "edit") {
                    Spacer(Modifier.height(8.dp))
                    NavSetting(
                        title = "Настроить кнопки",
                        subtitle = "Что на экране, а что здесь",
                        icon = Icons.Rounded.Tune,
                        onClick = { onOpen(PlayerPanel.Layout) },
                    )
                }
            }
        }
        PlayerPanel.Episodes -> {
            val current = state.playlist.indexOfFirst { it.id == state.episode?.id }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (current - 2).coerceAtLeast(0))
            SidePanel(panel.title, onClose, listState) {
                state.playlist.forEachIndexed { i, ep ->
                    item(key = ep.id) {
                        val number = episodeNumberText(ep.episodeNumber)
                        OptionRow(
                            title = ep.named(state.titles, state.names).name.ifBlank { number?.let { "Серия $it" } ?: "Серия ${i + 1}" },
                            subtitle = when {
                                i == current -> "Сейчас"
                                ep.seen -> "Просмотрено"
                                ep.lastPositionMs > 0 && ep.durationMs > 0 -> "Остановился на ${formatTime(ep.lastPositionMs)}"
                                else -> null
                            },
                            selected = i == current,
                            dimmed = ep.seen && i != current,
                            leading = number ?: "${i + 1}",
                            onClick = {
                                actions.playEpisode(ep.id)
                                onClose()
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.trackOptions(
    groups: List<Tracks.Group>,
    player: Player,
    type: Int,
    fallback: String,
    /** False — the tracks the video had while it opens again: shown, not chosen. */
    active: Boolean = true,
    onBeforePick: () -> Unit = {},
    onPick: (Tracks.Group) -> Unit = {},
) {
    var n = 0
    groups.forEach { group ->
        for (i in 0 until group.length) {
            n++
            val index = n
            val format = group.getTrackFormat(i)
            item {
                OptionRow(
                    title = trackLabel(format, "$fallback $index"),
                    subtitle = trackDetails(format, type),
                    selected = active && group.isTrackSelected(i),
                    enabled = active && group.isTrackSupported(i),
                    onClick = {
                        if (active) {
                            if (!group.isTrackSelected(i)) onBeforePick()
                            selectTrack(player, type, group, i)
                            onPick(group)
                        }
                    },
                )
            }
        }
    }
}

private fun trackLabel(format: Format, fallback: String): String =
    format.label?.takeIf { it.isNotBlank() }
        ?: format.language?.takeIf { it.isNotBlank() && it != "und" }?.let { languageName(it) }
        ?: fallback

/** [named] — the title is a name, not the language: the language goes here. */
private fun trackDetails(format: Format, type: Int, named: Boolean = format.label != null): String? = when (type) {
    C.TRACK_TYPE_AUDIO -> listOfNotNull(
        format.language?.takeIf { named && it != "und" }?.let { languageName(it) },
        when (format.channelCount) {
            1 -> "моно"
            2 -> "стерео"
            6 -> "5.1"
            8 -> "7.1"
            else -> null
        },
    ).joinToString(" · ").ifBlank { null }
    else -> format.language?.takeIf { format.label != null && it != "und" }?.let { languageName(it) }
}

private fun selectTrack(player: Player, type: Int, group: Tracks.Group?, index: Int) {
    val builder = player.trackSelectionParameters.buildUpon()
    if (group == null) {
        builder.clearOverridesOfType(type).setTrackTypeDisabled(type, true)
    } else {
        builder.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
    }
    player.trackSelectionParameters = builder.build()
}

@Composable
internal fun SidePanel(
    title: String,
    onClose: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    onBack: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxHeight()
            .width(360.dp)
            .clip(RoundedCornerShape(topStart = corner(28), bottomStart = corner(28)))
            .background(PlayerPanelBackground)
            .pointerInput(Unit) { detectTapGestures { } }
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
            .padding(top = 12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = if (onBack != null) 12.dp else 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onClick = onBack, size = 40.dp, filled = false)
                Spacer(Modifier.width(6.dp))
            }
            Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.weight(1f))
            RoundButton(Icons.Rounded.Close, "Закрыть", onClick = onClose, size = 40.dp, filled = false)
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 20.dp),
            content = content,
        )
    }
}

@Composable
internal fun HosterHeader(hoster: HosterItem, onRetry: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                hoster.name.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            hoster.error?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.72f))
            }
        }
        when {
            hoster.loading -> GradientSpinner(Modifier.size(18.dp), stroke = 2.dp)
            hoster.error != null -> Text(
                "Повторить",
                style = MaterialTheme.typography.labelMedium,
                color = Hikari.colors.accent,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onRetry).padding(horizontal = 8.dp, vertical = 4.dp),
            )
            hoster.videos != null && hoster.videos.isEmpty() -> Text(
                "пусто",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.4f),
            )
        }
    }
}

@Composable
internal fun OptionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
    dimmed: Boolean = false,
    leading: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(corner(16)))
            .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (!enabled) 0.4f else if (dimmed) 0.6f else 1f)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(corner(12)))
                    .background(if (selected) Color.White else GlassFill),
                contentAlignment = Alignment.Center,
            ) {
                Text(leading, style = MaterialTheme.typography.labelLarge, color = if (selected) Color(0xFF0B0B0C) else Color.White, maxLines = 1)
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f), maxLines = 1)
            }
        }
        if (selected && leading == null) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(24.dp).clip(CircleShape).background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF0B0B0C), modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** A button of the «Ещё» menu: its icon, name and what it shows now. */
@Composable
private fun MoreRow(control: PlayerControl, subtitle: String?, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(corner(16)))
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(GlassFill), contentAlignment = Alignment.Center) {
            Icon(control.icon(), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(control.title, style = MaterialTheme.typography.bodyLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun PanelHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.5f),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
internal fun SubtitleScaleRow(scale: Float, onChange: (Float) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(16)))
            .background(GlassFill)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(Icons.Rounded.TextDecrease, "Меньше", onClick = { onChange((scale - 0.1f).coerceAtLeast(0.5f)) }, size = 40.dp, filled = false)
        Text(
            "Размер ${(scale * 100).roundToInt()}%",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        RoundButton(Icons.Rounded.TextIncrease, "Больше", onClick = { onChange((scale + 0.1f).coerceAtMost(2.5f)) }, size = 40.dp, filled = false)
    }
}
