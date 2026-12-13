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

/** What the panel shows for [key]: options of a button or a fixed part, a list of buttons, the size and reset. */
@Composable
internal fun ColumnScope.EditorPanel(
    key: String,
    from: String?,
    layout: PlayerLayout,
    settings: AppSettings,
    actions: PlayerActions,
    dragging: PlayerControl?,
    accent: Color,
    onLayout: (PlayerLayout) -> Unit,
    onOpen: (String?, String?) -> Unit,
    onReset: () -> Unit,
    itemModifier: (PlayerControl, String) -> Modifier,
) {
    val control = PlayerControl.of(key)
    val back: (() -> Unit)? = from?.let { list -> { onOpen(list, null) } }
    val close = { onOpen(null, null) }
    Column(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 12.dp),
    ) {
        when {
            control != null -> ControlOptions(control, layout, settings, actions, onLayout, back, close)
            key == EditorPick.BACK -> FixedOptions("Кнопка «Назад»", Icons.AutoMirrored.Rounded.ArrowBack, "Системный жест «Назад» работает и без неё", close) {
                ToggleSetting("Показывать", null, settings.showBack, onChange = { v -> actions.editSettings { it.setShowBack(v) } })
            }
            key == EditorPick.TITLE -> FixedOptions("Название и серия", Icons.Rounded.Subtitles, "Текст в левом верхнем углу", close) {
                ToggleSetting("Показывать", null, settings.showTitle, onChange = { v -> actions.editSettings { it.setShowTitle(v) } })
            }
            key == EditorPick.SEEK -> FixedOptions(
                "Полоса перемотки",
                Icons.Rounded.FastForward,
                if (settings.swipeSeek) "Без неё перематывайте свайпом влево-вправо" else "Без неё перемотка — только кнопками",
                close,
            ) {
                ToggleSetting("Показывать", null, settings.showSeekBar, onChange = { v -> actions.editSettings { it.setShowSeekBar(v) } })
            }
            key == EditorPick.MORE -> ButtonList(
                list = EditorPick.MORE,
                title = "В «Ещё»",
                icon = Icons.Rounded.MoreHoriz,
                items = layout.overflow,
                layout = layout,
                dragging = dragging,
                onLayout = onLayout,
                onClose = close,
                itemModifier = itemModifier,
            )
            key == EditorPick.OFF -> ButtonList(
                list = EditorPick.OFF,
                title = "Скрыто",
                icon = Icons.Rounded.VisibilityOff,
                items = layout.removed,
                layout = layout,
                dragging = dragging,
                onLayout = onLayout,
                onClose = close,
                itemModifier = itemModifier,
            )
            else -> {
                OptionsHeader("Размер и сброс", Icons.Rounded.FormatSize, null, null, close)
                ChoiceSetting(
                    title = "Размер кнопок",
                    subtitle = null,
                    options = ControlScales.map { "${(it * 100).roundToInt()}%" },
                    selected = ControlScales.indexOfFirst { abs(it - settings.controlsScale) < 0.01f },
                    onSelect = { i -> actions.editSettings { it.setControlsScale(ControlScales[i]) } },
                )
                Tip("Тяните кнопку пальцем — подсветится место, куда она встанет. В списках «Ещё» и «Скрыто» кнопку сначала зажмите — обычный свайп их листает.")
                Tip("Перетащите на «В «Ещё»» — кнопка уйдёт в меню «Ещё»; на «Скрыть» — пропадёт совсем.")
                Tip("Нажмите на кнопку, название или полосу перемотки — откроются их настройки.")
                ResetChip(onReset)
            }
        }
    }
}

/** The buttons in «Ещё» or hidden ones: dragged back onto the player, or one tap — back to their place. */
@Composable
private fun ButtonList(
    list: String,
    title: String,
    icon: ImageVector,
    items: List<PlayerControl>,
    layout: PlayerLayout,
    dragging: PlayerControl?,
    onLayout: (PlayerLayout) -> Unit,
    onClose: () -> Unit,
    itemModifier: (PlayerControl, String) -> Modifier,
) {
    val more = list == EditorPick.MORE
    val moreShown = layout.zoneOf(PlayerControl.More) != null
    OptionsHeader(title, icon, if (items.isEmpty()) null else buttonsCount(items.size), null, onClose)
    when {
        more && !moreShown && items.isNotEmpty() -> {
            Text(
                "Кнопки «Ещё» нет на экране — эти кнопки в плеере не открыть.",
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            PlaceButton("Вернуть «Ещё» на экран", Icons.Rounded.MoreHoriz, active = false, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth()) {
                onLayout(layout.restore(PlayerControl.More))
            }
        }
        items.isEmpty() -> PanelHint(
            if (more) {
                "Пусто. Перетащите сюда кнопку на «В «Ещё»» — она уйдёт с экрана, но останется в меню «Ещё»."
            } else {
                "Пусто. Ненужную кнопку перетащите на «Скрыть» — её не будет ни на экране, ни в «Ещё»."
            },
        )
        else -> PanelHint(
            if (more) "В плеере открываются кнопкой «Ещё». Зажмите кнопку и перетащите на экран, или нажмите «На экран»"
            else "Их нет ни на экране, ни в «Ещё». Зажмите кнопку и перетащите на экран, или нажмите «На экран»",
        )
    }
    items.forEach { c ->
        Row(
            itemModifier(c, list)
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .alpha(if (dragging == c) 0.3f else 1f)
                .clip(RoundedCornerShape(corner(16)))
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .semantics { contentDescription = c.title },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(GlassFill), contentAlignment = Alignment.Center) {
                Icon(c.icon(), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(c.title, style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(GlassFill)
                    .clickable(onClickLabel = "На экран: ${c.title}", onClick = { onLayout(layout.restore(c)) })
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("На экран", style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1)
            }
        }
    }
}

private fun buttonsCount(n: Int): String {
    val word = when {
        n % 10 == 1 && n % 100 != 11 -> "кнопка"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "кнопки"
        else -> "кнопок"
    }
    return "$n $word"
}

@Composable
private fun Tip(text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)) {
        Box(Modifier.padding(top = 7.dp).size(5.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.5f)))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
    }
}

@Composable
private fun OptionsHeader(title: String, icon: ImageVector, subtitle: String?, onBack: (() -> Unit)?, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, "К списку", onClick = onBack, size = 36.dp, iconSize = 20.dp, filled = false)
            Spacer(Modifier.width(4.dp))
        }
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(corner(12))).background(Color.White), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = EditorInk, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f))
        }
        RoundButton(Icons.Rounded.Close, "Закрыть", onClick = onClose, size = 36.dp, iconSize = 20.dp, filled = false)
    }
}

@Composable
private fun FixedOptions(title: String, icon: ImageVector, hint: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    OptionsHeader(title, icon, "Всегда на своём месте", null, onClose)
    PanelHint(hint)
    content()
}

private fun placeText(layout: PlayerLayout, control: PlayerControl): String {
    val zone = layout.zoneOf(control) ?: return if (layout.isRemoved(control)) "Скрыта" else "В «Ещё»"
    val items = layout.items(zone)
    return if (items.size <= 1) zone.title else "${zone.title} · ${items.indexOf(control) + 1} из ${items.size}"
}

@Composable
private fun ControlOptions(
    control: PlayerControl,
    layout: PlayerLayout,
    settings: AppSettings,
    actions: PlayerActions,
    onLayout: (PlayerLayout) -> Unit,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val zone = layout.zoneOf(control)
    val removed = layout.isRemoved(control)
    OptionsHeader(control.title, control.icon(), placeText(layout, control), onBack, onClose)
    control.hint?.let { PanelHint(it) }
    ChoiceSetting(
        title = "Где на экране",
        subtitle = null,
        options = PlayerZone.entries.map { it.title },
        selected = zone?.ordinal ?: -1,
        onSelect = { i -> onLayout(layout.move(control, PlayerZone.entries[i])) },
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (control != PlayerControl.More) {
            PlaceButton("В «Ещё»", Icons.Rounded.MoreHoriz, active = zone == null && !removed, modifier = Modifier.weight(1f)) {
                onLayout(layout.insert(control, null, 0))
            }
        }
        PlaceButton("Скрыть", Icons.Rounded.VisibilityOff, active = removed, modifier = Modifier.weight(1f)) {
            onLayout(layout.remove(control))
        }
    }
    if (removed) {
        Text(
            "Кнопки нет ни на экране, ни в «Ещё». Чтобы вернуть, выберите место выше.",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.6f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
    if (zone != null && layout.items(zone).size > 1) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StepButton("Левее", Icons.AutoMirrored.Rounded.KeyboardArrowLeft, layout.canShift(control, -1), Modifier.weight(1f)) { onLayout(layout.shift(control, -1)) }
            StepButton("Правее", Icons.AutoMirrored.Rounded.KeyboardArrowRight, layout.canShift(control, 1), Modifier.weight(1f), iconAfter = true) { onLayout(layout.shift(control, 1)) }
        }
    }
    when (control) {
        PlayerControl.Rewind, PlayerControl.Forward -> SliderSetting(
            title = "Шаг перемотки",
            subtitle = "Общий для обеих кнопок и двойного касания",
            values = SeekSteps,
            value = settings.seekStepSec,
            valueText = { "$it с" },
            onChange = { v -> actions.editSettings { it.setSeekStep(v) } },
        )
        PlayerControl.Skip -> SliderSetting(
            title = "На сколько пропускать",
            subtitle = null,
            values = SkipSteps,
            value = settings.skipStepSec,
            valueText = { "+${durationText(it)}" },
            onChange = { v -> actions.editSettings { it.setSkipStep(v) } },
        )
        PlayerControl.Time -> ToggleSetting(
            title = "Сколько осталось",
            subtitle = "Вместо «прошло / всего»",
            checked = settings.showRemaining,
            onChange = { v -> actions.editSettings { it.setShowRemaining(v) } },
        )
        PlayerControl.Settings -> if (zone == null) {
            val reachable = !removed && layout.zoneOf(PlayerControl.More) != null
            Text(
                if (reachable) {
                    "Настройки откроются через «Ещё»."
                } else {
                    "Настроек нет ни на экране, ни в «Ещё». Вернуть кнопки можно в приложении: Другое → Плеер → «Вернуть кнопки плеера»."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (reachable) Color.White.copy(alpha = 0.6f) else Danger,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        PlayerControl.More -> PanelHint(
            if (layout.overflow.isEmpty()) {
                "Сейчас внутри пусто — все кнопки на экране или скрыты."
            } else {
                "Внутри: " + layout.overflow.joinToString(", ") { it.title.lowercase() } + "."
            },
        )
        else -> Unit
    }
    if (control.labeled) {
        ToggleSetting(
            title = "Только значок",
            subtitle = "Без подписи — занимает меньше места",
            checked = layout.isIconOnly(control),
            onChange = { v -> onLayout(layout.withIconOnly(control, v)) },
        )
    }
}

/** «В «Ещё»» / «Скрыть» in the options of a button; the current one is white. */
@Composable
private fun PlaceButton(text: String, icon: ImageVector, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .height(42.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else GlassFill)
            .border(1.dp, if (active) Color.White else GlassStroke, CircleShape)
            .clickable(enabled = !active, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(if (active) Icons.Rounded.Check else icon, contentDescription = null, tint = if (active) EditorInk else Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (active) EditorInk else Color.White, maxLines = 1)
    }
}

@Composable
private fun StepButton(
    text: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    iconAfter: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(GlassFill)
            .border(1.dp, GlassStroke, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.35f)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (!iconAfter) Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Color.White, modifier = Modifier.padding(horizontal = 4.dp))
        if (iconAfter) Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

/** Reset with a second tap instead of a dialog over the video. */
@Composable
private fun ResetChip(onReset: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) {
        if (armed) {
            delay(4_000)
            armed = false
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(corner(16)))
            .background(if (armed) Color(0x33FF6B6B) else Color.Transparent)
            .border(1.dp, if (armed) Color(0x66FF6B6B) else GlassStroke, RoundedCornerShape(corner(16)))
            .clickable {
                if (armed) {
                    armed = false
                    onReset()
                } else {
                    armed = true
                }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = if (armed) Danger else Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            if (armed) "Нажмите ещё раз — кнопки встанут как при установке" else "Вернуть как было",
            style = MaterialTheme.typography.bodyMedium,
            color = if (armed) Danger else Color.White,
        )
    }
}
