package app.hikari.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The top edge of a list melts away once it is scrolled: the rows slide softly under what stands above it (a switch,
 * a header) instead of being cut by a hard line. A mask, not a shade — it works over any background of any theme.
 * At the top of the list there is no fade.
 */
@Composable
fun Modifier.topEdgeFade(list: LazyListState, height: Dp = 22.dp): Modifier {
    val fade by animateDpAsState(if (list.canScrollBackward) height else 0.dp, tween(180), label = "edgeFade")
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val px = fade.toPx()
            if (px > 0.5f && size.height > px) {
                drawRect(
                    Brush.verticalGradient(0f to Color.Transparent, px / size.height to Color.Black),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
}

/** A short background-colored gradient keeps scrolling cards from meeting a fixed toolbar abruptly. */
@Composable
fun Modifier.topScrollGradient(list: LazyListState, height: Dp = 20.dp): Modifier {
    val fade by animateFloatAsState(if (list.canScrollBackward) 1f else 0f, tween(180), label = "topScrollGradient")
    val background = MaterialTheme.colorScheme.background
    return this.drawWithContent {
        drawContent()
        val px = height.toPx().coerceAtMost(size.height)
        if (fade > 0.001f && px > 0f) {
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(background.copy(alpha = fade), background.copy(alpha = 0f)),
                    endY = px,
                ),
                size = Size(size.width, px),
            )
        }
    }
}
