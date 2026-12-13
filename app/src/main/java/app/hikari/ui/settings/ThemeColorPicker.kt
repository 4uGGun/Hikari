package app.hikari.ui.settings

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hikari.data.ColorMath
import app.hikari.data.ThemeWords
import app.hikari.ui.theme.Hikari
import app.hikari.ui.theme.corner
import kotlinx.coroutines.delay

/** A finger on a box: the position from 0 to 1 on both axes, on the first touch and while it moves. */
private fun Modifier.dragPosition(onMove: (x: Float, y: Float) -> Unit): Modifier = pointerInput(Unit) {
    fun at(p: Offset) = onMove((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        at(down.position)
        drag(down.id) { change ->
            change.consume()
            at(change.position)
        }
    }
}

/**
 * «Сила цвета»: one pad instead of two sliders. To the right the buttons take more of the accent, up the
 * backgrounds lean to it. The words under the pad say where the finger is; a light tick marks every new word.
 */
@Composable
internal fun IntensityPad(
    colorful: Float,
    tint: Float,
    accent: Color,
    onChange: (colorful: Float, tint: Float) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 150.dp,
) {
    val haptic = LocalHapticFeedback.current
    val change by rememberUpdatedState(onChange)
    val scheme = MaterialTheme.colorScheme
    var words by remember { mutableStateOf(ThemeWords.colorful(colorful) to ThemeWords.tint(tint)) }
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(corner(18)))
                .background(scheme.surfaceContainerHighest)
                .background(Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = 0.85f))))
                .background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.45f), Color.Transparent)))
                .border(1.dp, scheme.outlineVariant, RoundedCornerShape(corner(18)))
                .dragPosition { x, y ->
                    val c = (x * 20).toInt() / 20f
                    val t = ((1f - y) * 20).toInt() / 20f
                    val next = ThemeWords.colorful(c) to ThemeWords.tint(t)
                    if (next != words) {
                        words = next
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    change(c, t)
                }
                .drawWithContent {
                    drawContent()
                    val r = 17.dp.toPx()
                    val c = Offset(
                        (colorful * size.width).coerceIn(r, size.width - r),
                        ((1f - tint) * size.height).coerceIn(r, size.height - r),
                    )
                    drawCircle(Color.Black.copy(alpha = 0.3f), radius = r, center = c)
                    drawCircle(Color.White, radius = 15.dp.toPx(), center = c)
                    drawCircle(accent, radius = 11.dp.toPx(), center = c)
                },
        ) {
            val label = MaterialTheme.typography.labelSmall
            val ink = scheme.onSurface.copy(alpha = 0.75f)
            Text("Цветной фон ↑", style = label, color = ink, modifier = Modifier.align(Alignment.TopStart).padding(10.dp))
            Text("Нейтральный фон", style = label, color = ink, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
            Text("Сочно →", style = label, color = ink, modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "${ThemeWords.colorful(colorful)} · ${ThemeWords.tint(tint)}",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The hues of the hue strip and of the «Свой» swatch. */
internal val HUES = listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map { Color(ColorMath.fromHsv(it, 1f, 1f)) }

/** The ready colours of a picker: bright accents, or the colour being edited in other hues (backgrounds, text). */
internal enum class PickerPalette { VIVID, SHADES }

/** Accents that look good on dark and light backgrounds alike. */
internal val VIVID_SWATCHES = listOf(
    0xFFFF5C8A, 0xFFFF6B6B, 0xFFFF8A3D, 0xFFFFB020, 0xFFE9D24A, 0xFF8BD450, 0xFF34D399,
    0xFF2EC4B6, 0xFF38BDF8, 0xFF4F8CFF, 0xFF7C6CFF, 0xFFA66BFF, 0xFFE06CF0, 0xFFB0B8C8,
).map { Color(it) }

/**
 * [color] in other hues at about its lightness: a dark background gets deep tints (navy, plum, emerald) and pure
 * black, a light one — pastels, text — the same. The tints are strong enough to be told apart in a swatch.
 */
internal fun shadeSwatches(color: Color): List<Color> {
    val hsv = ColorMath.toHsv(color.toArgb())
    val b = hsv[2]
    val (sat, bright) = when {
        b < 0.3f -> 0.55f to b.coerceIn(0.13f, 0.24f)
        b > 0.8f -> hsv[1].coerceIn(0.14f, 0.35f) to b
        else -> hsv[1].coerceAtLeast(0.3f) to b
    }
    val hues = listOf(0f, 25f, 45f, 95f, 150f, 185f, 210f, 235f, 265f, 295f, 330f)
    val neutrals = listOfNotNull(Color(ColorMath.fromHsv(0f, 0f, b)), Color.Black.takeIf { b < 0.3f })
    return (neutrals + hues.map { Color(ColorMath.fromHsv(it, sat, bright)) }).distinctBy { it.toArgb() }
}

/**
 * The colour picker of a step, made for a finger: ready colours in one tap, a wide pad for saturation and
 * brightness, a thick hue slider under it and one line with the colour, its HEX code and how well it reads.
 * [extra] goes under it (the «both modes» switch of the accent).
 */
@Composable
internal fun CompactColorPicker(
    color: Color,
    onChange: (Color) -> Unit,
    modifier: Modifier = Modifier,
    against: Color? = null,
    minRatio: Double = 4.5,
    palette: PickerPalette = PickerPalette.VIVID,
    extra: @Composable () -> Unit = {},
) {
    val change by rememberUpdatedState(onChange)
    val haptic = LocalHapticFeedback.current
    val start = remember { ColorMath.toHsv(color.toArgb()) }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var sat by remember { mutableFloatStateOf(start[1]) }
    var bright by remember { mutableFloatStateOf(start[2]) }
    var hex by remember { mutableStateOf(ColorMath.toHex(color.toArgb()).removePrefix("#")) }
    val argb = ColorMath.fromHsv(hue, sat, bright)
    LaunchedEffect(color) {
        if (color.toArgb() != argb) {
            val hsv = ColorMath.toHsv(color.toArgb())
            if (hsv[1] > 0f && hsv[2] > 0f) hue = hsv[0]
            sat = hsv[1]
            bright = hsv[2]
            hex = ColorMath.toHex(color.toArgb()).removePrefix("#")
        }
    }
    fun moved() {
        val c = ColorMath.fromHsv(hue, sat, bright)
        hex = ColorMath.toHex(c).removePrefix("#")
        change(Color(c))
    }
    fun pick(c: Color) {
        val hsv = ColorMath.toHsv(c.toArgb())
        if (hsv[1] > 0f) hue = hsv[0]
        sat = hsv[1]
        bright = hsv[2]
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        moved()
    }
    // The ready colours are made once, from the colour the editor opened with: they do not run from the finger.
    val swatches = remember(palette) { if (palette == PickerPalette.VIVID) VIVID_SWATCHES else shadeSwatches(color) }
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            swatches.forEach { c ->
                val on = c.toArgb() == argb
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .border(if (on) 3.dp else 1.dp, if (on) scheme.onSurface else scheme.outlineVariant, CircleShape)
                        .padding(if (on) 5.dp else 0.dp)
                        .clip(CircleShape)
                        .background(c)
                        .clickable { pick(c) }
                        .semantics { contentDescription = "Цвет " + ColorMath.toHex(c.toArgb()) },
                )
            }
        }
        // Saturation to the right, brightness up: wide, so a small move is a small change.
        Box(
            Modifier
                .fillMaxWidth()
                .height(112.dp)
                .clip(RoundedCornerShape(corner(16)))
                .background(Brush.horizontalGradient(listOf(Color.White, Color(ColorMath.fromHsv(hue, 1f, 1f)))))
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                .border(1.dp, scheme.outlineVariant, RoundedCornerShape(corner(16)))
                .dragPosition { x, y ->
                    sat = x
                    bright = 1f - y
                    moved()
                }
                .drawWithContent {
                    drawContent()
                    val r = 13.dp.toPx()
                    val c = Offset((sat * size.width).coerceIn(r, size.width - r), ((1f - bright) * size.height).coerceIn(r, size.height - r))
                    drawCircle(Color.Black.copy(alpha = 0.3f), radius = r + 1.dp.toPx(), center = c)
                    drawCircle(Color.White, radius = r, center = c)
                    drawCircle(Color(argb), radius = r - 3.dp.toPx(), center = c)
                },
        )
        // The hue: a thick strip with a big thumb.
        Box(
            Modifier
                .fillMaxWidth()
                .height(30.dp)
                .clip(CircleShape)
                .background(Brush.horizontalGradient(HUES))
                .dragPosition { x, _ ->
                    hue = x * 360f
                    if (sat < 0.05f) sat = 0.6f
                    if (bright < 0.05f) bright = 0.8f
                    moved()
                }
                .drawWithContent {
                    drawContent()
                    val r = size.height / 2
                    val x = (hue / 360f * size.width).coerceIn(r, size.width - r)
                    drawCircle(Color.Black.copy(alpha = 0.3f), radius = r, center = Offset(x, r))
                    drawCircle(Color.White, radius = r - 1.dp.toPx(), center = Offset(x, r))
                    drawCircle(Color(ColorMath.fromHsv(hue, 1f, 1f)), radius = r - 4.dp.toPx(), center = Offset(x, r))
                }
                .semantics { contentDescription = "Оттенок" },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val shape = RoundedCornerShape(corner(12))
            Box(
                Modifier
                    .size(42.dp)
                    .clip(shape)
                    .background(Color(argb))
                    .border(1.dp, scheme.outlineVariant, shape),
                contentAlignment = Alignment.Center,
            ) {
                // How text looks on the colour (or the colour as text on its background).
                if (against != null) Text("Аа", style = MaterialTheme.typography.labelLarge, color = against)
            }
            Row(
                Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(shape)
                    .background(scheme.surfaceContainerHigh)
                    .border(1.dp, if (ColorMath.parseHex(hex) == null) scheme.error else Color.Transparent, shape)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("#", style = MaterialTheme.typography.titleSmall, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(2.dp))
                BasicTextField(
                    value = hex,
                    onValueChange = { text ->
                        hex = text.removePrefix("#").take(8)
                        ColorMath.parseHex(hex)?.let { c ->
                            val hsv = ColorMath.toHsv(c)
                            hue = hsv[0]
                            sat = hsv[1]
                            bright = hsv[2]
                            change(Color(c or 0xFF000000.toInt()))
                        }
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleSmall.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.onSurface),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.weight(1f),
                )
            }
            if (against != null) {
                val ratio = ColorMath.contrast(argb, against.toArgb())
                val fine = ratio >= minRatio
                Row(
                    Modifier
                        .height(42.dp)
                        .clip(shape)
                        .background(if (fine) scheme.surfaceContainerHigh else scheme.errorContainer)
                        .then(
                            if (fine) {
                                Modifier
                            } else {
                                Modifier.clickable {
                                    val fixed = ColorMath.ensureContrast(argb, against.toArgb(), minRatio)
                                    val hsv = ColorMath.toHsv(fixed)
                                    sat = hsv[1]
                                    bright = hsv[2]
                                    moved()
                                }
                            },
                        )
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!fine) {
                        Icon(Icons.Rounded.AutoFixHigh, null, tint = scheme.onErrorContainer, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (fine) "Читается · ${"%.1f".format(ratio)}" else "Исправить",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (fine) scheme.onSurfaceVariant else scheme.onErrorContainer,
                        maxLines = 1,
                    )
                }
            }
        }
        extra()
    }
}
