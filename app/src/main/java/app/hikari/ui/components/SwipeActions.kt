package app.hikari.ui.components

import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.hikari.ui.theme.corner
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** One side of a swipe: shown under the card, done when the card is let go past the threshold. */
data class SwipeAction(val icon: ImageVector, val label: String, val color: Color, val onSwipe: () -> Unit)

/** Which action a release at [offset] triggers: past [threshold] to the right — [start], to the left — [end]. */
internal fun <T> swipeResult(offset: Float, threshold: Float, start: T?, end: T?): T? = when {
    offset >= threshold -> start
    offset <= -threshold -> end
    else -> null
}

/** Whether a card takes a drag that starts with [over] (positive — right): it has that side and the pages don't go there. */
internal fun swipeTakes(over: Float, hasStart: Boolean, hasEnd: Boolean, pagesTake: Boolean): Boolean = when {
    pagesTake -> false
    over > 0f -> hasStart
    over < 0f -> hasEnd
    else -> false
}

/**
 * A card that can be pulled aside: to the right — [start], to the left — [end] (null — that way is off).
 * The buttons on the card stay; the swipe is only a shortcut. A buzz tells the threshold is passed.
 */
@Composable
fun SwipeActions(
    start: SwipeAction?,
    end: SwipeAction?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    val limit = threshold * 1.4f
    val startNow by rememberUpdatedState(start)
    val endNow by rememberUpdatedState(end)
    val pagesNow by rememberUpdatedState(LocalPageSwipe.current)
    var drag by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableStateOf(false) }
    val back = remember { arrayOfNulls<Job>(1) }
    fun release() {
        val from = drag
        armed = false
        back[0] = scope.launch {
            animate(from, 0f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { v, _ -> drag = v }
        }
    }
    fun move(amount: Float) {
        val min = if (endNow != null) -limit else 0f
        val max = if (startNow != null) limit else 0f
        val next = (drag + amount).coerceIn(min, max)
        drag = next
        val nowArmed = abs(next) >= threshold
        if (nowArmed != armed) {
            armed = nowArmed
            if (nowArmed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    fun finish() {
        val act = swipeResult(drag, threshold, startNow, endNow)
        release()
        act?.onSwipe?.invoke()
    }
    Box(modifier) {
        val action = if (drag > 0f) start else if (drag < 0f) end else null
        if (action != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(corner(18)))
                    .background(action.color.copy(alpha = if (armed) 1f else 0.6f))
                    .padding(horizontal = 22.dp),
                contentAlignment = if (drag > 0f) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(action.icon, contentDescription = null, tint = Color.White)
                    Text(action.label, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset(drag.roundToInt(), 0) }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var overSlop = 0f
                        var yielded = false
                        val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            if (!yielded) {
                                if (swipeTakes(over, startNow != null, endNow != null, pagesNow?.invoke(over) == true)) {
                                    change.consume()
                                    overSlop = over
                                } else {
                                    // This way belongs to the pages (or there is no action): the card stays put.
                                    yielded = true
                                }
                            }
                        }
                        if (first != null) {
                            back[0]?.cancel()
                            move(overSlop)
                            val done = horizontalDrag(first.id) { change ->
                                move(change.positionChange().x)
                                change.consume()
                            }
                            if (done) finish() else release()
                        }
                    }
                },
        ) {
            content()
        }
    }
}

/** Colours under the cards: white text and icons stay readable on them in both themes. */
val SwipeFavorite = Color(0xFFD9962B)
val SwipeDelete = Color(0xFFD9534F)
val SwipePlay = Color(0xFF4A7FE0)
val SwipeDone = Color(0xFF3E9E62)
