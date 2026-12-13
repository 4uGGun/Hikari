package app.hikari.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.hikari.data.FabCorner
import app.hikari.ui.theme.Hikari
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val FAB_SIZE = 56.dp
private val FAB_MARGIN = 16.dp

/**
 * The round filter button of «Главная» («Фильтры → Плавающая»): it comes when the row of the filters has
 * scrolled away and goes when the row is back. A finger drags it anywhere; let go, it flies to the nearest
 * corner on a spring and stays there ([onCorner]). [bottom] keeps it above the bottom bar.
 */
@Composable
internal fun FloatingFilterButton(
    visible: Boolean,
    count: Int,
    corner: FabCorner,
    bottom: Dp,
    onCorner: (FabCorner) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val moved by rememberUpdatedState(onCorner)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val size = with(density) { FAB_SIZE.toPx() }
        val margin = with(density) { FAB_MARGIN.toPx() }
        val bottomPx = with(density) { bottom.toPx() }
        val topPx = margin
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        fun place(c: FabCorner) = Offset(
            if (c.start) margin else width - margin - size,
            if (c.top) topPx else height - bottomPx - size,
        )
        val offset = remember { Animatable(place(corner), Offset.VectorConverter) }
        var dragging by remember { mutableStateOf(false) }
        // The corner changed from outside, or the room changed size (rotation): go there.
        LaunchedEffect(corner, width, height, bottomPx) {
            if (!dragging) offset.animateTo(place(corner), spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow))
        }
        AnimatedVisibility(
            visible = visible,
            enter = scaleIn(spring(dampingRatio = 0.6f)) + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.offset { IntOffset(offset.value.x.roundToInt(), offset.value.y.roundToInt()) },
        ) {
            val colors = Hikari.colors
            Box(
                Modifier
                    .size(FAB_SIZE)
                    .graphicsLayer {
                        val s = if (dragging) 1.12f else 1f
                        scaleX = s
                        scaleY = s
                    }
                    .shadow(if (dragging) 14.dp else 8.dp, CircleShape)
                    .background(if (count > 0) colors.cta else colors.glass, CircleShape)
                    .border(1.dp, colors.glassBorder, CircleShape)
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = {
                                dragging = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDragEnd = {
                                dragging = false
                                val p = offset.value
                                val c = FabCorner.nearest(p.x + size / 2, p.y + size / 2, width, height)
                                moved(c)
                                scope.launch { offset.animateTo(place(c), spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessLow)) }
                            },
                            onDragCancel = {
                                dragging = false
                                scope.launch { offset.animateTo(place(corner), spring(dampingRatio = 0.7f)) }
                            },
                        ) { change, drag ->
                            change.consume()
                            scope.launch {
                                val p = offset.value + drag
                                offset.snapTo(Offset(p.x.coerceIn(0f, width - size), p.y.coerceIn(0f, height - size)))
                            }
                        }
                    }
                    .clickable(onClickLabel = "Фильтры", onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Tune, "Фильтры", tint = if (count > 0) colors.onCta else MaterialTheme.colorScheme.onSurface)
                if (count > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(18.dp)
                            .background(colors.accent, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("$count", style = MaterialTheme.typography.labelSmall, color = colors.onAccent, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
