package app.hikari.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.rounded.RecordVoiceOver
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
import androidx.compose.material.icons.rounded.Link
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

internal val EditorInk = Color(0xFF0B0B0C)
internal val Danger = Color(0xFFFF8A8A)
private val PanelBackground = Color(0xFF101219)
private val BarBackground = Color(0xE6101219)

internal fun PlayerControl.icon(): ImageVector = when (this) {
    PlayerControl.Quality -> Icons.Rounded.Hd
    PlayerControl.Includer -> Icons.Rounded.Link
    PlayerControl.Dub -> Icons.Rounded.RecordVoiceOver
    PlayerControl.Audio -> Icons.Rounded.Audiotrack
    PlayerControl.Subtitles -> Icons.Rounded.Subtitles
    PlayerControl.Speed -> Icons.Rounded.Speed
    PlayerControl.Pip -> Icons.Rounded.PictureInPictureAlt
    PlayerControl.Settings -> Icons.Rounded.Tune
    PlayerControl.Prev -> Icons.Rounded.SkipPrevious
    PlayerControl.Rewind -> replayIcon(10)
    PlayerControl.PlayPause -> Icons.Rounded.PlayArrow
    PlayerControl.Forward -> forwardIcon(10)
    PlayerControl.Next -> Icons.Rounded.SkipNext
    PlayerControl.Time -> Icons.Rounded.Schedule
    PlayerControl.Skip -> Icons.Rounded.FastForward
    PlayerControl.Resize -> Icons.Rounded.AspectRatio
    PlayerControl.Episodes -> Icons.AutoMirrored.Rounded.PlaylistPlay
    PlayerControl.NextLabeled -> Icons.Rounded.SkipNext
    PlayerControl.Lock -> Icons.Rounded.Lock
    PlayerControl.Mute -> Icons.AutoMirrored.Rounded.VolumeOff
    PlayerControl.Rotate -> Icons.Rounded.ScreenRotation
    PlayerControl.External -> Icons.AutoMirrored.Rounded.OpenInNew
    PlayerControl.More -> Icons.Rounded.MoreHoriz
}

/** What can be picked: a button, a fixed part of the player or one of the editor's own panels. */
internal object EditorPick {
    const val BACK = "back"
    const val TITLE = "title"
    const val SEEK = "seek"
    /** The buttons in «Ещё». */
    const val MORE = "@more"
    /** The buttons hidden completely. */
    const val OFF = "@off"
    /** Size of the buttons, tips and the reset. */
    const val GENERAL = "@general"
}

/** Where a dragged button lands. */
internal sealed interface Spot {
    data class Place(val zone: PlayerZone, val index: Int) : Spot
    data object More : Spot
    data object Off : Spot
}

/** Where things are on the screen right now; read only from gestures and drawing, never from composition. */
internal class EditorGeometry {
    var root: LayoutCoordinates? = null
    var moreTarget: LayoutCoordinates? = null
    var offTarget: LayoutCoordinates? = null
    val zones = HashMap<PlayerZone, LayoutCoordinates>()
    val items = HashMap<PlayerControl, LayoutCoordinates>()

    /** The scale the buttons are drawn at (the size of the buttons); the dragged button follows it. */
    var factor: Float = 1f

    fun bounds(c: LayoutCoordinates?): Rect? = c?.takeIf { it.isAttached }?.boundsInRoot()
    fun origin(): Offset = root?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
}

private fun distance(r: Rect, p: Offset): Float {
    val dx = max(max(r.left - p.x, 0f), p.x - r.right)
    val dy = max(max(r.top - p.y, 0f), p.y - r.bottom)
    return kotlin.math.sqrt(dx * dx + dy * dy)
}

/**
 * The options panel goes to the side away from what it is about, so the button stays in view:
 * `true` — the start (left) in landscape, the top in portrait.
 */
private fun panelAtStart(pick: String?, layout: PlayerLayout, landscape: Boolean): Boolean {
    val control = pick?.let(PlayerControl::of)
    val zone = control?.let(layout::zoneOf)
    return if (landscape) {
        when (zone) {
            PlayerZone.Top, PlayerZone.BottomEnd, PlayerZone.SeekEnd -> true
            PlayerZone.Center -> layout.items(zone).indexOf(control) >= layout.items(zone).size / 2
            else -> false
        }
    } else {
        zone == PlayerZone.BottomStart || zone == PlayerZone.BottomEnd ||
            zone == PlayerZone.SeekStart || zone == PlayerZone.SeekEnd || pick == EditorPick.SEEK
    }
}

/**
 * «Кнопки плеера»: the player at its real size over the whole screen. Buttons are dragged between the places of the
 * player and onto «В «Ещё»» or «Скрыть» that appear while dragging; a tap on a button opens its options in a panel
 * on the far side. The toolbar in the middle opens the lists of buttons in «Ещё» and hidden ones, the size and the
 * reset. Every change is saved at once.
 */
@Composable
internal fun PlayerLayoutEditor(
    settings: AppSettings,
    actions: PlayerActions,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    initialSelected: PlayerControl? = null,
    initialPick: String? = null,
) {
    // The editor keeps its own copy so quick drags never act on a not yet saved layout.
    var layout by remember { mutableStateOf(settings.playerLayout) }
    var pick by rememberSaveable { mutableStateOf(initialSelected?.key ?: initialPick) }
    // The list a button was opened from: its panel gets a way back.
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    // What the panel was opened for and the layout then: the panel stays on its side while the button moves.
    var anchor by remember { mutableStateOf(initialSelected?.key to settings.playerLayout) }
    var lastPick by remember { mutableStateOf(pick) }
    var dragging by remember { mutableStateOf<PlayerControl?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var pressedAt by remember { mutableStateOf(Offset.Zero) }
    var hover by remember { mutableStateOf<Spot?>(null) }
    val geo = remember { EditorGeometry() }
    val currentActions by rememberUpdatedState(actions)
    val accent = Hikari.colors.accent
    val density = LocalDensity.current
    val slop = with(density) { 14.dp.toPx() }
    val near = with(density) { 56.dp.toPx() }
    val travel = with(density) { 20.dp.toPx() }
    val currentHaptic by rememberUpdatedState(LocalHapticFeedback.current)

    LaunchedEffect(pick) { if (pick != null) lastPick = pick }

    fun update(next: PlayerLayout) {
        layout = next
        currentActions.editSettings { it.setPlayerLayout(next) }
    }

    fun open(key: String?, list: String? = null) {
        if (key != null && list == null) anchor = key to layout
        pick = key
        from = list
    }

    fun spotAt(p: Offset, dragged: PlayerControl): Spot? {
        fun hit(c: LayoutCoordinates?) = geo.bounds(c)?.let { Rect(it.left - slop, it.top - slop, it.right + slop, it.bottom + slop).contains(p) } == true
        if (hit(geo.offTarget)) return Spot.Off
        if (dragged != PlayerControl.More && hit(geo.moreTarget)) return Spot.More
        val rects = geo.zones.mapNotNull { (z, c) -> geo.bounds(c)?.let { z to it } }
        val zone = rects.filter { (_, r) -> distance(r, p) <= slop }.minByOrNull { (_, r) -> (r.center - p).getDistance() }?.first
            ?: rects.minByOrNull { (_, r) -> distance(r, p) }?.takeIf { (_, r) -> distance(r, p) <= near }?.first
            ?: return null
        val others = layout.items(zone) - dragged
        val index = others.count { c -> geo.bounds(geo.items[c])?.let { it.center.x < p.x } ?: false }
        return Spot.Place(zone, index)
    }

    fun drop(c: PlayerControl, spot: Spot): PlayerLayout = when (spot) {
        is Spot.Place -> layout.insert(c, spot.zone, spot.index)
        Spot.More -> layout.insert(c, null, 0)
        Spot.Off -> layout.remove(c)
    }

    /** Where the accent bar of the drop place goes, in the editor's own coordinates. */
    fun indicator(spot: Spot, dragged: PlayerControl, gap: Float, width: Float): Rect? {
        val zone = (spot as? Spot.Place)?.zone ?: return null
        val zr = geo.bounds(geo.zones[zone]) ?: return null
        val others = (layout.items(zone) - dragged).mapNotNull { geo.bounds(geo.items[it]) }
        val h = (others.maxOfOrNull { it.height } ?: (zr.height * 0.6f)).coerceAtMost(zr.height)
        val x = when {
            others.isEmpty() -> zr.center.x
            spot.index <= 0 -> others.first().left - gap / 2
            spot.index >= others.size -> others.last().right + gap / 2
            else -> (others[spot.index - 1].right + others[spot.index].left) / 2
        }
        val o = geo.origin()
        return Rect(x - width / 2 - o.x, zr.center.y - h / 2 - o.y, x + width / 2 - o.x, zr.center.y + h / 2 - o.y)
    }

    /**
     * A button that can be picked up: on the mock-up right away, in a list ([list]) of the panel — after a long
     * press, so a swipe scrolls the list. Nothing is dropped until the finger has really moved away.
     */
    fun Modifier.dragHandle(c: PlayerControl, list: String?): Modifier = this
        .onGloballyPositioned { geo.items[c] = it }
        .pointerInput(c, list) { detectTapGestures(onTap = { open(c.key, list) }) }
        .pointerInput(c, list) {
            val onStart = { local: Offset ->
                val coords = geo.items[c]
                pointer = coords?.takeIf { it.isAttached }?.localToRoot(local) ?: Offset.Zero
                pressedAt = pointer
                dragging = c
                hover = null
                if (list != null) currentHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            val onMove = { change: PointerInputChange, amount: Offset ->
                change.consume()
                pointer += amount
                val next = if ((pointer - pressedAt).getDistance() < travel) null else spotAt(pointer, c)
                if (next != hover) hover = next
            }
            val onEnd = {
                hover?.let { s -> update(drop(c, s)) }
                dragging = null
                hover = null
            }
            val onCancel = {
                dragging = null
                hover = null
            }
            if (list != null) {
                detectDragGesturesAfterLongPress(onDragStart = onStart, onDragEnd = onEnd, onDragCancel = onCancel, onDrag = onMove)
            } else {
                detectDragGestures(onDragStart = onStart, onDragEnd = onEnd, onDragCancel = onCancel, onDrag = onMove)
            }
        }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .onGloballyPositioned { geo.root = it },
    ) {
        val landscape = maxWidth > maxHeight
        val factor = settings.controlsScale.coerceIn(0.6f, 1.6f)
        SideEffect { geo.factor = factor }
        val atStart = panelAtStart(anchor.first, anchor.second, landscape)
        val panelWidth = (maxWidth * 0.42f).coerceIn(280.dp, 380.dp)
        val panelOpen = pick != null
        // With the panel open the bar moves into the free part of the screen and keeps only icons.
        val compact = maxWidth < 680.dp || (landscape && panelOpen)
        val bandShift by animateDpAsState(
            if (landscape && panelOpen) (if (atStart) panelWidth / 2 else -panelWidth / 2) else 0.dp,
            label = "bandShift",
        )

        Mockup(
            layout = layout,
            settings = settings,
            pick = pick,
            dragging = dragging,
            hover = hover,
            accent = accent,
            geo = geo,
            factor = factor,
            itemModifier = { c -> Modifier.dragHandle(c, null) },
            onPick = { open(it) },
            band = {
                Toolbar(
                    layout = layout,
                    settings = settings,
                    pick = pick,
                    dragging = dragging,
                    hover = hover,
                    accent = accent,
                    geo = geo,
                    compact = compact,
                    onBack = onBack,
                    onOpen = { key -> open(if (pick == key) null else key) },
                    onClose = onClose,
                )
            },
            bandShift = bandShift,
            bandBelow = !landscape && panelOpen && atStart,
            modifier = Modifier.fillMaxSize(),
        )

        // Options of what is picked, away from it. Faded while a button is dragged so every place stays visible.
        val fade by animateFloatAsState(if (dragging != null) 0.14f else 1f, label = "panelFade")
        AnimatedVisibility(
            visible = pick != null,
            modifier = Modifier.align(
                when {
                    landscape && atStart -> Alignment.CenterStart
                    landscape -> Alignment.CenterEnd
                    atStart -> Alignment.TopCenter
                    else -> Alignment.BottomCenter
                },
            ),
            enter = fadeIn() + if (landscape) slideInHorizontally { if (atStart) -it / 3 else it / 3 } else slideInVertically { if (atStart) -it / 3 else it / 3 },
            exit = fadeOut(),
        ) {
            val key = pick ?: lastPick ?: return@AnimatedVisibility
            val shape = RoundedCornerShape(corner(24))
            Column(
                Modifier
                    .then(
                        if (landscape) {
                            Modifier.width(panelWidth).fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.displayCutout.only(if (atStart) WindowInsetsSides.Start else WindowInsetsSides.End))
                        } else {
                            Modifier.fillMaxWidth().height(maxHeight * 0.46f)
                        },
                    )
                    .padding(8.dp)
                    .graphicsLayer { alpha = fade }
                    .clip(shape)
                    .background(PanelBackground)
                    .border(1.dp, GlassStroke, shape)
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                EditorPanel(
                    key = key,
                    from = from,
                    layout = layout,
                    settings = settings,
                    actions = actions,
                    dragging = dragging,
                    accent = accent,
                    onLayout = ::update,
                    onOpen = { k, list -> open(k, list) },
                    onReset = {
                        actions.editSettings { it.resetPlayerLayout() }
                        layout = PlayerLayout.Default
                    },
                    itemModifier = { c, list -> Modifier.dragHandle(c, list) },
                )
            }
        }

        // The drop place and the button under the finger.
        val dragged = dragging
        if (dragged != null) {
            val gap = with(density) { 6.dp.toPx() }
            val barW = with(density) { 4.dp.toPx() }
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val spot = hover ?: return@drawBehind
                        val r = indicator(spot, dragged, gap, barW) ?: return@drawBehind
                        drawRoundRect(accent, topLeft = r.topLeft, size = r.size, cornerRadius = CornerRadius(barW, barW))
                    },
            )
            val mockScale = remember(density, geo.factor) { Density(density.density * geo.factor, density.fontScale) }
            CompositionLocalProvider(LocalDensity provides mockScale) {
                Box(
                    Modifier
                        .offset { (pointer - geo.origin()).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }
                        .layout { measurable, constraints ->
                            val p = measurable.measure(constraints)
                            layout(0, 0) { p.place(-p.width / 2, -p.height - 6.dp.roundToPx()) }
                        }
                        .alpha(if (hover is Spot.Off) 0.5f else 1f)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(2.dp, if (hover is Spot.Off) Danger else accent, CircleShape)
                        .padding(3.dp),
                ) {
                    MockItem(dragged, layout, settings, center = dragged == PlayerControl.PlayPause && (hover as? Spot.Place)?.zone == PlayerZone.Center)
                }
            }
        }
    }
}

/**
 * The editor's own bar in the free space under the top buttons: lists «Ещё» and «Скрыто», the size, «Готово».
 * While a button is dragged it turns into the two drop targets «В «Ещё»» and «Скрыть».
 */
@Composable
private fun Toolbar(
    layout: PlayerLayout,
    settings: AppSettings,
    pick: String?,
    dragging: PlayerControl?,
    hover: Spot?,
    accent: Color,
    geo: EditorGeometry,
    compact: Boolean,
    onBack: (() -> Unit)?,
    onOpen: (String) -> Unit,
    onClose: () -> Unit,
) {
    if (dragging != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (dragging != PlayerControl.More) {
                DropTarget(
                    text = "В «Ещё»",
                    hint = "в меню кнопки «Ещё»",
                    icon = Icons.Rounded.MoreHoriz,
                    hovered = hover == Spot.More,
                    color = accent,
                    modifier = Modifier.onGloballyPositioned { geo.moreTarget = it },
                )
            }
            DropTarget(
                text = "Скрыть",
                hint = "совсем, если не нужна",
                icon = Icons.Rounded.VisibilityOff,
                hovered = hover == Spot.Off,
                color = Danger,
                modifier = Modifier.onGloballyPositioned { geo.offTarget = it },
            )
        }
        return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(BarBackground)
                .border(1.dp, GlassStroke, CircleShape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", onClick = onBack, size = 40.dp, filled = false)
            val moreGone = layout.zoneOf(PlayerControl.More) == null && layout.overflow.isNotEmpty()
            ToolChip(Icons.Rounded.MoreHoriz, "Ещё", "${layout.overflow.size}", active = pick == EditorPick.MORE, warn = moreGone, compact = compact) { onOpen(EditorPick.MORE) }
            ToolChip(Icons.Rounded.VisibilityOff, "Скрыто", "${layout.removed.size}", active = pick == EditorPick.OFF, compact = compact) { onOpen(EditorPick.OFF) }
            ToolChip(
                Icons.Rounded.FormatSize,
                "Размер",
                "${(settings.controlsScale * 100).roundToInt()}%",
                active = pick == EditorPick.GENERAL,
                compact = compact,
            ) { onOpen(EditorPick.GENERAL) }
            Spacer(Modifier.width(2.dp))
            Row(
                Modifier
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .clickable(onClickLabel = "Готово", onClick = onClose)
                    .padding(horizontal = if (compact) 10.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Check, contentDescription = if (compact) "Готово" else null, tint = EditorInk, modifier = Modifier.size(20.dp))
                if (!compact) {
                    Spacer(Modifier.width(6.dp))
                    Text("Готово", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = EditorInk)
                }
            }
        }
        if (pick == null) {
            Text(
                "Тяните кнопки по экрану · нажмите на кнопку — её настройки",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.75f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun ToolChip(
    icon: ImageVector,
    label: String,
    value: String,
    active: Boolean,
    compact: Boolean,
    warn: Boolean = false,
    onClick: () -> Unit,
) {
    val content = if (active) EditorInk else Color.White
    Row(
        Modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else Color.Transparent)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "$label: $value" }
            .padding(horizontal = if (compact) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
            if (warn) Box(Modifier.align(Alignment.TopEnd).size(7.dp).clip(CircleShape).background(Danger))
        }
        Spacer(Modifier.width(6.dp))
        if (!compact) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
            Spacer(Modifier.width(6.dp))
        }
        Text(value, style = MaterialTheme.typography.labelLarge, color = content.copy(alpha = 0.6f), maxLines = 1)
    }
}

/** «В «Ещё»» / «Скрыть» while a button is dragged; lights up under the finger. */
@Composable
private fun DropTarget(text: String, hint: String, icon: ImageVector, hovered: Boolean, color: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(corner(20))
    Row(
        modifier
            .defaultMinSize(minWidth = 190.dp)
            .height(60.dp)
            .clip(shape)
            .background(if (hovered) color.copy(alpha = 0.3f) else BarBackground)
            .drawBehind {
                val w = (if (hovered) 2.5.dp else 1.5.dp).toPx()
                drawRoundRect(
                    if (hovered) color else Color.White.copy(alpha = 0.5f),
                    topLeft = Offset(w / 2, w / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                    cornerRadius = CornerRadius(20.dp.toPx()),
                    style = Stroke(width = w, pathEffect = if (hovered) null else PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))),
                )
            }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (hovered) color else Color.White, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(text, style = MaterialTheme.typography.titleSmall, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(hint, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f), maxLines = 1)
        }
    }
}
