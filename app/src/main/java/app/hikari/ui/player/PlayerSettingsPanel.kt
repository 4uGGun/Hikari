package app.hikari.ui.player

import androidx.compose.material.icons.rounded.Flag
import app.hikari.catalog.SkipAlign
import app.hikari.catalog.signedSeconds
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import app.hikari.data.AppSettings
import app.hikari.data.TapAction
import app.hikari.ui.theme.corner
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private val Ink = Color(0xFF0B0B0C)

/** Every second up to a minute, then a few long steps. */
internal val SeekSteps = (1..60).toList() + listOf(75, 90, 120)

/** «Пропустить»: to the second, from 5 s to 3 min. */
internal val SkipSteps = (5..180).toList()

/** Seconds a swipe across the whole screen moves: fine steps for short ranges, coarser for long ones. */
internal val SwipeRangeSteps = (10..120 step 5).toList() + (130..300 step 10).toList() + (330..600 step 30).toList()
internal val DefaultSpeeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
internal val HoldSpeeds = listOf(0f, 1.5f, 2f, 3f)
internal val MarkPercents = listOf(80, 85, 90, 95)
internal val HideDelays = listOf(2000, 3500, 5000, 8000, 0)
internal val ControlScales = listOf(0.85f, 1f, 1.15f, 1.3f)
private val SideTapActions = listOf(TapAction.Seek, TapAction.PlayPause, TapAction.None)
private val CenterTapActions = listOf(TapAction.PlayPause, TapAction.Resize, TapAction.None)

/** «1 мин 30 с» for a duration in seconds. */
internal fun durationText(sec: Int): String = when {
    sec < 60 -> "$sec с"
    sec % 60 == 0 -> "${sec / 60} мин"
    else -> "${sec / 60} мин ${sec % 60} с"
}

/** The index of the value of [values] closest to [value] — stored values may come from older versions. */
internal fun nearestIndex(values: List<Int>, value: Int): Int = values.indices.minBy { abs(values[it] - value) }

internal fun hideText(ms: Int): String = when {
    ms <= 0 -> "Никогда"
    ms % 1000 == 0 -> "${ms / 1000} с"
    else -> "${ms / 1000},${ms % 1000 / 100} с"
}

/**
 * «Настройки плеера»: everything about watching, changed without leaving the video.
 * Every change applies at once and is saved for the next videos.
 */
internal fun LazyListScope.playerSettings(
    settings: AppSettings,
    actions: PlayerActions,
    resizeIndex: Int,
    onResize: (Int) -> Unit,
    onOpenLayout: () -> Unit,
    skip: SkipInfo? = null,
) {
    item(key = "s_screen") { SettingsSection("Кнопки и экран") }
    item(key = "s_layout") {
        val layout = settings.playerLayout
        NavSetting(
            title = "Кнопки плеера",
            subtitle = "На экране ${layout.shownCount} · в «Ещё» ${layout.overflow.size}" +
                (if (layout.removed.isNotEmpty()) " · скрыто ${layout.removed.size}" else "") + ". Перетаскивайте по местам",
            icon = Icons.Rounded.Dashboard,
            onClick = onOpenLayout,
        )
    }
    item(key = "s_scale") {
        ChoiceSetting(
            title = "Размер кнопок",
            subtitle = null,
            options = ControlScales.map { "${(it * 100).roundToInt()}%" },
            selected = ControlScales.indexOfFirst { abs(it - settings.controlsScale) < 0.01f },
            onSelect = { i -> actions.editSettings { it.setControlsScale(ControlScales[i]) } },
        )
    }
    item(key = "s_hide") {
        ChoiceSetting(
            title = "Прятать кнопки через",
            subtitle = "Пока видео идёт и экран не трогают",
            options = HideDelays.map(::hideText),
            selected = HideDelays.indexOf(settings.controlsHideMs),
            onSelect = { i -> actions.editSettings { it.setControlsHideMs(HideDelays[i]) } },
        )
    }

    item(key = "s_gestures") { SettingsSection("Жесты") }
    item(key = "s_swipe") {
        ToggleSetting(
            title = "Перемотка свайпом",
            subtitle = "Проведите влево или вправо и отпустите",
            checked = settings.swipeSeek,
            onChange = { v -> actions.editSettings { it.setSwipeSeek(v) } },
        )
    }
    if (settings.swipeSeek) {
        item(key = "s_swipe_range") {
            SliderSetting(
                title = "Чувствительность свайпа",
                subtitle = "Сколько перематывает свайп через весь экран",
                values = SwipeRangeSteps,
                value = settings.swipeSeekRangeSec,
                valueText = ::durationText,
                startLabel = "Меньше, точнее",
                endLabel = "Больше, быстрее",
                onChange = { v -> actions.editSettings { it.setSwipeSeekRange(v) } },
            )
        }
    }
    item(key = "s_brightness") {
        ToggleSetting(
            title = "Яркость",
            subtitle = "Свайп вверх-вниз " + if (settings.swapLevelSides) "справа" else "слева",
            checked = settings.gestureBrightness,
            onChange = { v -> actions.editSettings { it.setGestureBrightness(v) } },
        )
    }
    item(key = "s_volume") {
        ToggleSetting(
            title = "Громкость",
            subtitle = "Свайп вверх-вниз " + if (settings.swapLevelSides) "слева" else "справа",
            checked = settings.gestureVolume,
            onChange = { v -> actions.editSettings { it.setGestureVolume(v) } },
        )
    }
    if (settings.gestureBrightness || settings.gestureVolume) {
        item(key = "s_swap") {
            ToggleSetting(
                title = "Поменять стороны",
                subtitle = "Яркость справа, громкость слева",
                checked = settings.swapLevelSides,
                onChange = { v -> actions.editSettings { it.setSwapLevelSides(v) } },
            )
        }
    }
    item(key = "s_tap_sides") {
        ChoiceSetting(
            title = "Двойное касание по краям",
            subtitle = null,
            options = SideTapActions.map { it.title },
            selected = SideTapActions.indexOf(settings.doubleTapSides),
            onSelect = { i -> actions.editSettings { it.setDoubleTapSides(SideTapActions[i]) } },
        )
    }
    item(key = "s_tap_center") {
        ChoiceSetting(
            title = "Двойное касание в центре",
            subtitle = if (settings.doubleTapSides == TapAction.None && settings.doubleTapCenter == TapAction.None) "Без двойных касаний экран откликается быстрее" else null,
            options = CenterTapActions.map { it.title },
            selected = CenterTapActions.indexOf(settings.doubleTapCenter),
            onSelect = { i -> actions.editSettings { it.setDoubleTapCenter(CenterTapActions[i]) } },
        )
    }
    item(key = "s_seek") {
        SliderSetting(
            title = "Шаг перемотки",
            subtitle = "Двойное касание и кнопки «Назад» / «Вперёд»",
            values = SeekSteps,
            value = settings.seekStepSec,
            valueText = { "$it с" },
            onChange = { v -> actions.editSettings { it.setSeekStep(v) } },
        )
    }
    item(key = "s_hold") {
        ChoiceSetting(
            title = "Удержание экрана",
            subtitle = "Временное ускорение, пока палец на экране",
            options = HoldSpeeds.map { if (it == 0f) "Выкл" else speedText(it) },
            selected = HoldSpeeds.indexOfFirst { abs(it - settings.holdSpeed) < 0.01f },
            onSelect = { i -> actions.editSettings { it.setHoldSpeed(HoldSpeeds[i]) } },
        )
    }

    item(key = "s_playback") { SettingsSection("Воспроизведение") }
    item(key = "s_skip") {
        SliderSetting(
            title = "Кнопка «Пропустить»",
            subtitle = "Когда источник не знает, где опенинг",
            values = SkipSteps,
            value = settings.skipStepSec,
            valueText = { "+${durationText(it)}" },
            onChange = { v -> actions.editSettings { it.setSkipStep(v) } },
        )
    }
    item(key = "s_aniskip") {
        ToggleSetting(
            title = "Опенинги из AniSkip",
            subtitle = "Искать, где опенинг и эндинг, если источник их не отметил",
            checked = settings.aniSkip,
            onChange = { v -> actions.editSettings { it.setAniSkip(v) } },
        )
    }
    item(key = "s_autoskip") {
        ToggleSetting(
            title = "Пропускать опенинги",
            subtitle = "И пересказ в начале серии — сами, через пару секунд, которые можно отменить. Выключено — только кнопка «Пропустить»",
            checked = settings.autoSkipOpening,
            onChange = { v -> actions.editSettings { it.setAutoSkipOpening(v) } },
        )
    }
    item(key = "s_autoskip_ed") {
        ToggleSetting(
            title = "Пропускать эндинги",
            subtitle = "С «Следующая серия сама» вместо этого сразу предлагается следующая серия",
            checked = settings.autoSkipEnding,
            onChange = { v -> actions.editSettings { it.setAutoSkipEnding(v) } },
        )
    }
    if (settings.aniSkip && skip != null && (skip.hasOpening || skip.hasEnding || skip.manual)) {
        item(key = "s_skip_marks") { SettingsSection("Метки AniSkip · " + skip.dub.ifBlank { "эта озвучка" }) }
        if (skip.hasOpening) {
            item(key = "s_skip_op") {
                NavSetting(
                    title = "Опенинг начинается сейчас",
                    subtitle = skipPartText(skip.opening) + ". Если пропуск мимо — поставьте видео на первый кадр опенинга и нажмите: сдвиг запомнится для этой озвучки во всех сериях",
                    icon = Icons.Rounded.Flag,
                    onClick = { actions.markSkip(ending = false) },
                )
            }
        }
        if (skip.hasEnding) {
            item(key = "s_skip_ed") {
                NavSetting(
                    title = "Эндинг начинается сейчас",
                    subtitle = skipPartText(skip.ending) + ". Нужно, если у озвучки свои титры или баннер в конце",
                    icon = Icons.Rounded.Flag,
                    onClick = { actions.markSkip(ending = true) },
                )
            }
        }
        if (skip.manual) {
            item(key = "s_skip_reset") {
                ResetSetting(
                    "Сбросить поправку озвучки",
                    "Нажмите ещё раз — метки снова по длине видео",
                    onReset = { actions.resetSkip() },
                )
            }
        }
    }
    item(key = "s_speed") {
        ChoiceSetting(
            title = "Скорость по умолчанию",
            subtitle = "С неё начинается каждая серия",
            options = DefaultSpeeds.map(::speedText),
            selected = DefaultSpeeds.indexOfFirst { abs(it - settings.defaultSpeed) < 0.01f },
            onSelect = { i -> actions.editSettings { it.setDefaultSpeed(DefaultSpeeds[i]) } },
        )
    }
    item(key = "s_autoplay") {
        ToggleSetting(
            title = "Следующая серия сама",
            subtitle = "Автовоспроизведение после конца серии",
            checked = settings.autoplayNext,
            onChange = { v -> actions.editSettings { it.setAutoplayNext(v) } },
        )
    }
    item(key = "s_mark") {
        ChoiceSetting(
            title = "Считать просмотренной",
            subtitle = "После какой части серии",
            options = MarkPercents.map { "$it%" },
            selected = MarkPercents.indexOf(settings.markSeenPercent),
            onSelect = { i -> actions.editSettings { it.setMarkSeenPercent(MarkPercents[i]) } },
        )
    }
    if (actions.pipSupported) {
        item(key = "s_pip") {
            ToggleSetting(
                title = "Картинка в картинке",
                subtitle = "Сворачивать в окно при выходе из плеера",
                checked = settings.autoPip,
                onChange = { v -> actions.editSettings { it.setAutoPip(v) } },
            )
        }
    }

    item(key = "s_picture") { SettingsSection("Изображение и субтитры") }
    item(key = "s_resize") {
        ChoiceSetting(
            title = "Формат кадра",
            subtitle = null,
            options = ResizeModes.map { it.second },
            selected = resizeIndex,
            onSelect = onResize,
        )
    }
    item(key = "s_subs") {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("Размер субтитров", style = MaterialTheme.typography.bodyLarge, color = Color.White)
            Spacer(Modifier.height(8.dp))
            SubtitleScaleRow(settings.subtitleScale, actions::setSubtitleScale)
        }
    }
    item(key = "s_reset") {
        ResetSetting(
            title = "Сбросить настройки плеера",
            confirm = "Нажмите ещё раз — кнопки, жесты и воспроизведение станут как при установке",
            onReset = { actions.editSettings { it.resetPlayer() } },
        )
    }
    item(key = "s_hint") {
        Text(
            "Изменения применяются сразу и сохраняются для следующих серий.",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        )
    }
}

/** A row that opens a deeper page of the settings. */
@Composable
internal fun NavSetting(title: String, subtitle: String?, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(corner(18)))
            .background(GlassFill)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(corner(12))).background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Ink, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Color.White)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f))
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Color.White.copy(alpha = 0.7f))
    }
}

/** A destructive action that asks for a second tap instead of a dialog over the video. */
@Composable
internal fun ResetSetting(title: String, confirm: String, onReset: () -> Unit) {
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
            .padding(top = 14.dp)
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
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = if (armed) Color(0xFFFF8A8A) else Color.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (armed) Color(0xFFFF8A8A) else Color.White)
            if (armed) Text(confirm, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun SettingsSection(title: String) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = 0.55f),
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 18.dp, bottom = 2.dp),
    )
}

/** A setting with a few values as glass chips; the chosen one is white. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChoiceSetting(
    title: String,
    subtitle: String?,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = Color.White)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f))
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEachIndexed { i, label ->
                val isSelected = i == selected
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) Ink else Color.White,
                    maxLines = 1,
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) Color.White else GlassFill)
                        .border(1.dp, if (isSelected) Color.Transparent else GlassStroke, CircleShape)
                        .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(i) })
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** An on/off setting; the whole row toggles it. */
@Composable
internal fun ToggleSetting(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corner(16)))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Color.White)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f))
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink,
                checkedTrackColor = Color.White,
                checkedBorderColor = Color.White,
                uncheckedThumbColor = Color.White.copy(alpha = 0.75f),
                uncheckedTrackColor = GlassFill,
                uncheckedBorderColor = GlassStroke,
            ),
        )
    }
}

/**
 * A setting with many values: a slider for the rough value and −/+ for the exact one. The value is shown while
 * dragging and saved when the finger is lifted.
 */
@Composable
internal fun SliderSetting(
    title: String,
    subtitle: String?,
    values: List<Int>,
    value: Int,
    valueText: (Int) -> String,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    startLabel: String? = null,
    endLabel: String? = null,
) {
    // Follows the saved value; while it is being changed it runs ahead of it.
    var shown by remember(values, value) { mutableIntStateOf(nearestIndex(values, value)) }
    fun stepBy(delta: Int) {
        val next = (shown + delta).coerceIn(0, values.lastIndex)
        if (next == shown) return
        shown = next
        onChange(values[next])
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = Color.White)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f))
            }
            Spacer(Modifier.width(10.dp))
            Text(valueText(values[shown]), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Rounded.Remove, "Меньше", onClick = { stepBy(-1) }, enabled = shown > 0, size = 36.dp, iconSize = 20.dp)
            Slider(
                value = shown.toFloat(),
                onValueChange = { shown = it.roundToInt().coerceIn(0, values.lastIndex) },
                onValueChangeFinished = { if (values[shown] != value) onChange(values[shown]) },
                valueRange = 0f..values.lastIndex.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
                    .semantics { stateDescription = valueText(values[shown]) },
            )
            RoundButton(Icons.Rounded.Add, "Больше", onClick = { stepBy(1) }, enabled = shown < values.lastIndex, size = 36.dp, iconSize = 20.dp)
        }
        if (startLabel != null || endLabel != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 42.dp)) {
                Text(startLabel.orEmpty(), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.5f))
                Spacer(Modifier.weight(1f))
                Text(endLabel.orEmpty(), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.5f))
            }
        }
    }
}

/** How the AniSkip mark of a part was placed on the video now playing. */
private fun skipPartText(part: SkipAlign.Part?): String {
    if (part == null) return "Метка AniSkip не подошла к этому видео"
    return when (part.how) {
        SkipAlign.How.AS_IS -> "Метка AniSkip подходит как есть"
        SkipAlign.How.GUESS ->
            "Сдвинута на " + signedSeconds(part.shift) + ": видео этой озвучки " +
                (if (part.delta > 0) "длиннее" else "короче") + " на " + abs(part.delta).roundToInt() + " с"
        SkipAlign.How.MANUAL -> "Сдвиг " + signedSeconds(part.shift) + " задан вручную"
    }
}
