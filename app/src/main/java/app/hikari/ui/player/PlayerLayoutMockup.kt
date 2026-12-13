package app.hikari.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.hikari.data.AppSettings
import app.hikari.data.PlayerControl
import app.hikari.data.PlayerLayout
import app.hikari.data.PlayerZone
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The player at its real size: same places, same buttons, the video replaced by a gradient. [band] — the editor's
 * bar, placed in the free space between the top buttons and the center.
 */
@Composable
internal fun Mockup(
    layout: PlayerLayout,
    settings: AppSettings,
    pick: String?,
    dragging: PlayerControl?,
    hover: Spot?,
    accent: Color,
    geo: EditorGeometry,
    factor: Float,
    itemModifier: (PlayerControl) -> Modifier,
    onPick: (String?) -> Unit,
    band: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    bandShift: Dp = 0.dp,
    bandBelow: Boolean = false,
) {
    val outer = LocalDensity.current
    val scaled = remember(outer, factor) { Density(outer.density * factor, outer.fontScale) }
    val cutout = WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
    val hovered = (hover as? Spot.Place)?.zone

    @Composable
    fun Zone(zone: PlayerZone, spacing: Dp, mod: Modifier = Modifier) {
        val items = layout.items(zone)
        ZoneBox(
            zone = zone,
            empty = items.isEmpty() || items == listOf(dragging),
            dragging = dragging != null,
            hovered = hovered == zone,
            accent = accent,
            geo = geo,
            spacing = spacing,
            modifier = mod,
        ) {
            items.forEach { c ->
                MockSlot(
                    selected = pick == c.key,
                    lifted = dragging == c,
                    accent = accent,
                    modifier = itemModifier(c),
                ) { MockItem(c, layout, settings, center = zone == PlayerZone.Center) }
            }
        }
    }

    Box(
        modifier
            .background(Brush.linearGradient(listOf(Color(0xFF2A3350), Color(0xFF151824), Color(0xFF3A2433))))
            .pointerInput(Unit) { detectTapGestures { onPick(null) } },
    ) {
        CompositionLocalProvider(LocalDensity provides scaled) {
            Box(
                Modifier.fillMaxWidth().height(150.dp).align(Alignment.TopCenter)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))),
            )
            Box(
                Modifier.fillMaxWidth().height(190.dp).align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))),
            )
        }
        Layout(
            contents = listOf(
                {
                    CompositionLocalProvider(LocalDensity provides scaled) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FixedPart(shown = settings.showBack, selected = pick == EditorPick.BACK, accent = accent, label = "Кнопка «Назад»", onClick = { onPick(EditorPick.BACK) }) {
                                Box(Modifier.size(44.dp).clip(CircleShape).background(GlassFill), contentAlignment = Alignment.Center) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            FixedPart(
                                shown = settings.showTitle,
                                selected = pick == EditorPick.TITLE,
                                accent = accent,
                                label = "Название и серия",
                                onClick = { onPick(EditorPick.TITLE) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
                                    Text("Название аниме", style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("Серия 5", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.72f), maxLines = 1)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Zone(PlayerZone.Top, 6.dp)
                        }
                    }
                },
                { CompositionLocalProvider(LocalDensity provides scaled) { Zone(PlayerZone.Center, 28.dp) } },
                {
                    CompositionLocalProvider(LocalDensity provides scaled) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 14.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Zone(PlayerZone.SeekStart, 6.dp)
                                Zone(PlayerZone.SeekEnd, 6.dp)
                            }
                            FixedPart(
                                shown = settings.showSeekBar,
                                selected = pick == EditorPick.SEEK,
                                accent = accent,
                                label = "Полоса перемотки",
                                onClick = { onPick(EditorPick.SEEK) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                                    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
                                    Box(Modifier.fillMaxWidth(0.32f).height(4.dp).clip(CircleShape).background(Color.White))
                                    Box(Modifier.fillMaxWidth(0.32f), contentAlignment = Alignment.CenterEnd) {
                                        Box(Modifier.size(14.dp).clip(CircleShape).background(Color.White))
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Zone(PlayerZone.BottomStart, 6.dp)
                                Spacer(Modifier.weight(1f).defaultMinSize(minWidth = 12.dp))
                                Zone(PlayerZone.BottomEnd, 6.dp)
                            }
                        }
                    }
                },
                band,
            ),
            modifier = Modifier.fillMaxSize().windowInsetsPadding(cutout),
        ) { (topM, centerM, bottomM, bandM), constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val top = topM.map { it.measure(loose) }
            val center = centerM.map { it.measure(loose) }
            val bottom = bottomM.map { it.measure(loose) }
            val bar = bandM.map { it.measure(loose) }
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            layout(w, h) {
                val topH = top.maxOfOrNull { it.height } ?: 0
                val centerH = center.maxOfOrNull { it.height } ?: 0
                val centerTop = (h - centerH) / 2
                val bottomTop = h - (bottom.maxOfOrNull { it.height } ?: 0)
                top.forEach { it.place(0, 0) }
                center.forEach { it.place((w - it.width) / 2, (h - it.height) / 2) }
                bottom.forEach { it.place(0, h - it.height) }
                // Centered in the gap under the top buttons (or above the bottom ones while a panel covers the top);
                // on a very small screen it may cover the center a bit.
                val shift = bandShift.roundToPx()
                bar.forEach {
                    val x = ((w - it.width) / 2 + shift).coerceIn(0, (w - it.width).coerceAtLeast(0))
                    val y = if (bandBelow) {
                        val gapTop = centerTop + centerH
                        gapTop + ((bottomTop - gapTop - it.height) / 2).coerceAtLeast(0)
                    } else {
                        topH + ((centerTop - topH - it.height) / 2).coerceAtLeast(0)
                    }
                    it.place(x, y)
                }
            }
        }
    }
}

/** A place of the player buttons can be dropped into; outlined while editing, accent under the finger. */
@Composable
private fun ZoneBox(
    zone: PlayerZone,
    empty: Boolean,
    dragging: Boolean,
    hovered: Boolean,
    accent: Color,
    geo: EditorGeometry,
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val color = when {
        hovered -> accent
        dragging -> Color.White.copy(alpha = 0.45f)
        else -> Color.White.copy(alpha = 0.18f)
    }
    Row(
        modifier
            .onGloballyPositioned { geo.zones[zone] = it }
            .clip(RoundedCornerShape(corner(16)))
            .background(if (hovered) accent.copy(alpha = 0.14f) else Color.Transparent)
            .drawBehind {
                val w = (if (hovered) 2.dp else 1.dp).toPx()
                drawRoundRect(
                    color,
                    topLeft = Offset(w / 2, w / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                    cornerRadius = CornerRadius(16.dp.toPx()),
                    style = Stroke(width = w, pathEffect = if (hovered) null else PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                )
            }
            .semantics { contentDescription = zone.title }
            .defaultMinSize(minWidth = 64.dp, minHeight = 46.dp)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        if (empty) {
            Text(
                "пусто",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.45f),
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun MockSlot(
    selected: Boolean,
    lifted: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .alpha(if (lifted) 0.25f else 1f)
            .then(if (selected && !lifted) Modifier.border(2.dp, accent, CircleShape) else Modifier)
            .padding(2.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Back button, title and seek bar: they stay in place, a tap shows or hides them. */
@Composable
private fun FixedPart(
    shown: Boolean,
    selected: Boolean,
    accent: Color,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(corner(14)))
            .then(if (selected) Modifier.border(2.dp, accent, RoundedCornerShape(corner(14))) else Modifier)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .alpha(if (shown) 1f else 0.28f)
            .padding(2.dp),
    ) { content() }
}

/** A button as the player draws it, without its action. */
@Composable
internal fun MockItem(control: PlayerControl, layout: PlayerLayout, settings: AppSettings, center: Boolean) {
    val step = settings.seekStepSec
    val icon = when (control) {
        PlayerControl.Rewind -> replayIcon(step)
        PlayerControl.Forward -> forwardIcon(step)
        PlayerControl.PlayPause -> Icons.Rounded.Pause
        else -> control.icon()
    }
    when {
        center && control == PlayerControl.PlayPause -> Box(
            Modifier.size(80.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.94f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = control.title, tint = EditorInk, modifier = Modifier.size(42.dp)) }
        center -> {
            val big = control == PlayerControl.Rewind || control == PlayerControl.Forward
            Box(Modifier.size(if (big) 56.dp else 48.dp).semantics { contentDescription = control.title }, contentAlignment = Alignment.Center) {
                if (big) {
                    SeekStepIcon(step, forward = control == PlayerControl.Forward, size = 30.dp, tint = Color.White)
                } else {
                    Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                }
            }
        }
        control == PlayerControl.Time -> Text(
            if (settings.showRemaining) "−16:18" else "7:42 / 24:00",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
        )
        control == PlayerControl.NextLabeled -> MockChip("Следующая", Icons.Rounded.SkipNext)
        control.labeled && !layout.isIconOnly(control) -> MockChip(
            when (control) {
                PlayerControl.Quality -> "1080p"
                PlayerControl.Dub -> "AniLibria"
                PlayerControl.Speed -> speedText(settings.defaultSpeed)
                PlayerControl.Skip -> "+${settings.skipStepSec} с"
                PlayerControl.Resize -> ResizeModes.getOrNull(settings.resizeMode)?.second ?: "Вписать"
                PlayerControl.Episodes -> "Серии"
                else -> control.title
            },
            icon,
        )
        else -> Box(Modifier.size(42.dp).clip(CircleShape).background(GlassFill).semantics { contentDescription = control.title }, contentAlignment = Alignment.Center) {
            if (control == PlayerControl.Rewind || control == PlayerControl.Forward) {
                SeekStepIcon(step, forward = control == PlayerControl.Forward, size = 22.dp, tint = Color.White)
            } else {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun MockChip(text: String, icon: ImageVector) {
    Row(
        Modifier
            .height(38.dp)
            .clip(CircleShape)
            .background(GlassFill)
            .border(1.dp, GlassStroke, CircleShape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1)
    }
}
