package app.hikari.ui.shorts

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Slider
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.hikari.data.DEFAULT_CAPTION_HEIGHT
import kotlin.math.roundToInt
import androidx.compose.material3.FilterChip
import app.hikari.data.ShortsCaptionStyle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.delay

@Composable
internal fun CaptionOptions(state: ModelState, error: String?, select: (CaptionModel?) -> Unit) {
    Text("Генерация субтитров", style = MaterialTheme.typography.titleSmall)
    Text("Русская речь распознаётся на устройстве. Модель скачается при первом выборе. Small работает медленнее Base.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.selectableGroup()) {
        for (model in listOf(null) + CaptionModel.entries) {
            val active = (state.downloading ?: state.selected) == model
            Row(
                Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton) { select(model) }
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = active, onClick = null)
                Text(model?.title ?: "Без субтитров", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                if (model != null) {
                    val detail = when (model) {
                        CaptionModel.TINY -> "Быстрее"
                        CaptionModel.BASE -> "Баланс"
                        CaptionModel.SMALL -> "Точнее"
                    }
                    val size = if (model in state.installed) "на устройстве" else "${(model.size + 500_000) / 1_000_000} МБ"
                    Text("$detail · $size", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    state.downloading?.let { model ->
        LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Загрузка ${model.title} · ${state.percent}%", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { select(state.selected) }) { Text("Отменить") }
        }
    }
    (state.error ?: error?.takeIf { state.selected != null })?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

internal data class ActiveCaption(val words: List<CaptionWord>, val index: Int)

internal fun activeCaption(lines: List<List<CaptionWord>>, position: Long): ActiveCaption? {
    val words = lines.lastOrNull { position in it.first().start until it.last().end } ?: return null
    return ActiveCaption(words, words.indexOfLast { it.start <= position })
}

@Composable
internal fun BoxScope.ShortCaption(
    player: Player, model: CaptionModel, id: String, style: ShortsCaptionStyle,
    lines: kotlinx.coroutines.flow.StateFlow<Map<CaptionKey, List<List<CaptionWord>>>>,
    height: Int,
) {
    val cache by lines.collectAsStateWithLifecycle()
    var current by remember(player, id, model) { mutableStateOf<ActiveCaption?>(null) }
    LaunchedEffect(player, id, model, cache) {
        while (true) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            val key = CaptionKey(model, id, pos / CAPTION_WINDOW * CAPTION_WINDOW)
            current = cache[key]?.let { activeCaption(it, pos) }
            delay(if (player.isPlaying) 40 else 160)
        }
    }
    val caption = current ?: return
    Box(Modifier.fillMaxSize().zIndex(1.5f).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 124.dp),
        contentAlignment = captionAlignment(height)) {
        CaptionText(caption, style)
    }
}

// Only travel inside the space between the top bar and the title/actions.
private fun captionAlignment(height: Int) = BiasAlignment(0f, 1f - height.coerceIn(0, 100) / 50f)

@Composable
internal fun CaptionStylePicker(
    style: ShortsCaptionStyle, height: Int, onHeightChange: (Int) -> Unit, onChange: (ShortsCaptionStyle) -> Unit,
) {
    var previewHeight by remember(height) { mutableStateOf(height) }
    Text("Стиль субтитров", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ShortsCaptionStyle.entries.forEach { option ->
            FilterChip(selected = style == option, onClick = { onChange(option) }, label = { Text(option.title) })
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 144.dp)
        .background(Color(0xFF262436), RoundedCornerShape(16.dp)).padding(10.dp),
        contentAlignment = captionAlignment(previewHeight)) {
        val example = remember { listOf("Ты", "меня", "слышишь?").mapIndexed { i, s ->
            CaptionWord(s, i * 600L, (i + 1) * 600L)
        } }
        var index by remember { mutableStateOf(0) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(600)
                index = (index + 1) % example.size
            }
        }
        CaptionText(ActiveCaption(example, index), style)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Высота субтитров · $previewHeight%", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = {
            previewHeight = DEFAULT_CAPTION_HEIGHT
            onHeightChange(previewHeight)
        }) { Text("Сбросить") }
    }
    Slider(
        value = previewHeight.toFloat(), valueRange = 0f..100f,
        onValueChange = { previewHeight = it.roundToInt() },
        onValueChangeFinished = { onHeightChange(previewHeight) },
        modifier = Modifier.semantics { contentDescription = "Высота субтитров" },
    )
}

@Composable
private fun CaptionText(caption: ActiveCaption, style: ShortsCaptionStyle, modifier: Modifier = Modifier) {
    val single = style == ShortsCaptionStyle.WORD
    val classic = style == ShortsCaptionStyle.CLASSIC
    val neon = style == ShortsCaptionStyle.NEON
    val fontSize = when {
        single -> 30
        classic -> 20
        else -> 24
    }
    val scale = remember(style, caption.words, if (single) caption.index else 0) { Animatable(if (classic) 1f else 0.92f) }
    LaunchedEffect(scale) { if (!classic) scale.animateTo(1f, tween(125)) }
    val accent = when {
        neon -> Color(0xFF59FFF2)
        classic -> Color.White
        else -> Color(0xFFFFE35A)
    }
    Text(
        buildAnnotatedString {
            caption.words.forEachIndexed { i, word ->
                if (single && i != caption.index) return@forEachIndexed
                if (length > 0) append(' ')
                val active = i == caption.index
                withStyle(SpanStyle(color = if (active) accent else Color.White,
                    shadow = if (neon && active) Shadow(accent, blurRadius = 14f) else null)) {
                    append(if (neon || single) word.text.uppercase() else word.text)
                }
            }
        },
        modifier = modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .background(Color.Black.copy(alpha = if (single) 0f else if (classic) 0.78f else 0.55f),
                RoundedCornerShape(if (classic) 4.dp else 12.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        style = TextStyle(fontSize = fontSize.sp, lineHeight = (fontSize + 5).sp,
            fontWeight = if (classic) FontWeight.Medium else FontWeight.Black,
            textAlign = TextAlign.Center, shadow = Shadow(Color.Black, blurRadius = 6f)),
    )
}
