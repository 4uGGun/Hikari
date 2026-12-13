package app.hikari.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import app.hikari.data.SeasonEffect
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** One falling (or floating) thing: [x] and [y] are fractions of the screen, [size] is in dp. */
private class Particle(
    val x: Float,
    val y: Float,
    val speed: Float,
    val size: Float,
    val sway: Float,
    val phase: Float,
    val spin: Float,
    val color: Color,
)

/**
 * Seasonal decorations over the screens: sakura petals, snow, autumn leaves or fireflies. They are only
 * drawn (no touches, nothing for TalkBack), and a frame redraws the canvas without recomposing anything.
 */
@Composable
fun SeasonEffects(effect: SeasonEffect, modifier: Modifier = Modifier, animate: Boolean = true) {
    val kind = remember(effect) { effect.resolve(Calendar.getInstance().get(Calendar.MONTH) + 1) } ?: return
    val dark = Hikari.colors.isDark
    val particles = remember(kind, dark) { particles(kind, dark) }
    var time by remember { mutableLongStateOf(0L) }
    if (animate) {
        LaunchedEffect(kind) {
            val start = withFrameMillis { it } - time
            while (true) withFrameMillis { time = it - start }
        }
    }
    Canvas(modifier.fillMaxSize()) {
        val t = time / 1000f
        for (p in particles) particle(kind, p, t)
    }
}

private fun DrawScope.particle(kind: SeasonEffect, p: Particle, t: Float) {
    val unit = 1.dp.toPx()
    val w = size.width
    val h = size.height
    val r = p.size * unit
    if (kind == SeasonEffect.FIREFLIES) {
        val at = Offset(
            (p.x + sin(t * 0.35f * p.speed + p.phase) * 0.05f) * w,
            (p.y + sin(t * 0.25f * p.speed + p.phase * 1.7f) * 0.04f) * h,
        )
        val glow = 0.25f + 0.75f * (sin(t * 1.6f * p.speed + p.phase) + 1f) / 2f
        drawCircle(
            brush = Brush.radialGradient(listOf(p.color.copy(alpha = 0.4f * glow), Color.Transparent), center = at, radius = r * 5f),
            radius = r * 5f,
            center = at,
        )
        drawCircle(p.color.copy(alpha = 0.85f * glow), radius = r, center = at)
        return
    }
    val margin = 24f * unit
    val travel = h + margin * 2f
    val y = (p.y * travel + t * p.speed * 28f * unit) % travel - margin
    val span = w + margin * 2f
    val wind = if (kind == SeasonEffect.SNOW) 0f else t * 5f * unit
    val rawX = p.x * span + wind + sin(t * 0.8f + p.phase) * p.sway * 18f * unit
    val x = ((rawX % span) + span) % span - margin
    val at = Offset(x, y)
    if (kind == SeasonEffect.SNOW) {
        drawCircle(p.color, radius = r, center = at)
        return
    }
    val long = if (kind == SeasonEffect.LEAVES) 2.6f else 2.2f
    rotate(p.spin * t + p.phase * 57f, pivot = at) {
        drawOval(p.color, topLeft = Offset(at.x - r * long / 2f, at.y - r * 0.65f), size = Size(r * long, r * 1.3f))
    }
}

private fun particles(kind: SeasonEffect, dark: Boolean): List<Particle> {
    val random = Random(kind.ordinal * 7919 + 17)
    val colors = when (kind) {
        SeasonEffect.SAKURA -> listOf(Color(0xFFF8C3D3), Color(0xFFF4A9C0), Color(0xFFFFDCE6))
        SeasonEffect.LEAVES -> listOf(Color(0xFFE0782F), Color(0xFFC9462C), Color(0xFFE8B23A), Color(0xFFB5652A))
        SeasonEffect.FIREFLIES ->
            if (dark) listOf(Color(0xFFE6F57A), Color(0xFFC8F080)) else listOf(Color(0xFFB7A21E), Color(0xFF8FB33A))
        else -> listOf(if (dark) Color.White else Color(0xFFB4C2D4))
    }
    val alpha = when (kind) {
        SeasonEffect.SNOW -> if (dark) 0.7f else 0.9f
        SeasonEffect.FIREFLIES -> 1f
        else -> 0.75f
    }
    val count = when (kind) {
        SeasonEffect.SNOW -> 36
        SeasonEffect.FIREFLIES -> 16
        else -> 20
    }
    return List(count) {
        Particle(
            x = random.nextFloat(),
            y = random.nextFloat(),
            speed = 0.6f + random.nextFloat() * 0.9f,
            size = when (kind) {
                SeasonEffect.SNOW -> 1.4f + random.nextFloat() * 2.4f
                SeasonEffect.FIREFLIES -> 1.6f + random.nextFloat() * 1.4f
                else -> 3f + random.nextFloat() * 3f
            },
            sway = 0.4f + random.nextFloat(),
            phase = random.nextFloat() * 2f * PI.toFloat(),
            spin = (random.nextFloat() - 0.5f) * 120f,
            color = colors[random.nextInt(colors.size)].copy(alpha = alpha),
        )
    }
}
