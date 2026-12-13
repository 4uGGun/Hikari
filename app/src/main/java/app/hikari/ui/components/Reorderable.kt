package app.hikari.ui.components

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.hikari.ui.theme.corner

/**
 * The scrolling list a [ReorderableColumn] sits in: while a row is dragged to the edge of [viewport],
 * the list scrolls on by itself.
 */
class ReorderScroll(val state: ScrollableState, internal val bottomInset: Dp = 0.dp) {
    internal var viewport: LayoutCoordinates? = null

    /** Put on the scrolling list itself. */
    val modifier: Modifier = Modifier.onGloballyPositioned { viewport = it }
}

/**
 * Where the dragged row of [order] lands when its top is at [top] (in the column): it takes the place of a
 * neighbour once it has covered half of it. Returns the new order and the row's top in its new place.
 */
internal fun <K> reorderStep(order: List<K>, dragged: K, top: Float, heights: (K) -> Float, gap: Float): Pair<List<K>, Float> {
    val list = order.toMutableList()
    var i = list.indexOf(dragged)
    if (i < 0) return order to 0f
    fun slotTop(index: Int): Float = (0 until index).sumOf { (heights(list[it]) + gap).toDouble() }.toFloat()
    var slot = slotTop(i)
    while (i < list.lastIndex) {
        val next = heights(list[i + 1])
        if (top - slot < next / 2f + gap) break
        list[i] = list[i + 1].also { list[i + 1] = list[i] }
        i++
        slot = slotTop(i)
    }
    while (i > 0) {
        val prev = heights(list[i - 1])
        if (slot - top < prev / 2f + gap) break
        list[i] = list[i - 1].also { list[i - 1] = list[i] }
        i--
        slot = slotTop(i)
    }
    return list to slot
}

/**
 * A short list whose rows are rearranged by holding one and dragging it: a plain swipe still scrolls the
 * screen. The dragged row stays inside the list (it cannot be pulled out over what comes after), and the
 * screen scrolls by itself when it is held at the edge. The new order goes to [onMove] when the row is let go.
 */
@Composable
fun <T> ReorderableColumn(
    items: List<T>,
    keyOf: (T) -> Any,
    onMove: (List<T>) -> Unit,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    scroll: ReorderScroll? = null,
    row: @Composable (item: T, dragging: Boolean, dragModifier: Modifier) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val gap = with(density) { spacing.toPx() }
    val edge = with(density) { 72.dp.toPx() }
    val maxSpeed = with(density) { 14.dp.toPx() }
    // The order while dragging and right after the drop, until the saved order comes back.
    var local by remember { mutableStateOf<List<Any>?>(null) }
    var dragging by remember { mutableStateOf<Any?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    // Where the finger is, in the column, and where it holds the row.
    var finger by remember { mutableFloatStateOf(0f) }
    var grab by remember { mutableFloatStateOf(0f) }
    var autoSpeed by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<Any, Int>() }
    val column = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val rows = remember { HashMap<Any, LayoutCoordinates>() }
    val keys = items.map(keyOf)
    val byKey = items.associateBy(keyOf)
    val order = local?.takeIf { it.size == keys.size && it.toSet() == keys.toSet() } ?: keys
    LaunchedEffect(keys) {
        val l = local
        if (dragging == null && l != null && (l == keys || l.toSet() != keys.toSet())) local = null
    }
    val currentOrder by rememberUpdatedState(order)
    val currentMove by rememberUpdatedState(onMove)
    val currentItems by rememberUpdatedState(byKey)

    fun columnHeight(list: List<Any>): Float = list.sumOf { (heights[it] ?: 0).toDouble() }.toFloat() + gap * (list.size - 1).coerceAtLeast(0)

    /** Moves the dragged row under the finger, inside the column. */
    fun follow() {
        val k = dragging ?: return
        val list = local ?: currentOrder
        val h = (heights[k] ?: 0).toFloat()
        val top = (finger - grab).coerceIn(0f, (columnHeight(list) - h).coerceAtLeast(0f))
        val (next, slot) = reorderStep(list, k, top, { (heights[it] ?: 0).toFloat() }, gap)
        local = next
        offset = top - slot
    }

    /**
     * How fast the list should scroll by itself: only while the finger holds the row at an edge of the
     * list and the column goes on beyond that edge. Zero — no frames are asked for.
     */
    fun edgeSpeed(): Float {
        val s = scroll ?: return 0f
        val vp = s.viewport?.takeIf { it.isAttached } ?: return 0f
        val col = column[0]?.takeIf { it.isAttached } ?: return 0f
        val bottom = vp.size.height - with(density) { s.bottomInset.toPx() }
        val box = vp.localBoundingBoxOf(col, clipBounds = false)
        val y = vp.localPositionOf(col, Offset(0f, finger)).y
        return when {
            y < edge && box.top < 0f -> -maxSpeed * ((edge - y) / edge).coerceIn(0.2f, 1f)
            y > bottom - edge && box.bottom > bottom -> maxSpeed * ((y - bottom + edge) / edge).coerceIn(0.2f, 1f)
            else -> 0f
        }
    }

    if (scroll != null) {
        LaunchedEffect(autoSpeed != 0f) {
            while (autoSpeed != 0f && dragging != null) {
                withFrameNanos { }
                val moved = scroll.state.scrollBy(autoSpeed)
                if (moved == 0f) {
                    // The end of the list.
                    autoSpeed = 0f
                    break
                }
                // The list moved under a finger that stayed put.
                finger += moved
                follow()
                autoSpeed = edgeSpeed()
            }
        }
    }

    Column(
        modifier.onGloballyPositioned { column[0] = it },
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        order.forEach { k ->
            val item = byKey[k] ?: return@forEach
            key(k) {
                val isDragged = dragging == k
                val dragModifier = Modifier
                    .onGloballyPositioned { rows[k] = it }
                    .pointerInput(k) {
                        fun inColumn(local: Offset): Float? {
                            val col = column[0]?.takeIf { it.isAttached } ?: return null
                            val own = rows[k]?.takeIf { it.isAttached } ?: return null
                            return col.localPositionOf(own, local).y
                        }
                        detectDragGesturesAfterLongPress(
                            onDragStart = { start ->
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                local = currentOrder
                                dragging = k
                                offset = 0f
                                val at = inColumn(start) ?: 0f
                                finger = at
                                // The row's own top: the finger keeps holding the row where it took it.
                                grab = at - (inColumn(Offset.Zero) ?: at)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                inColumn(change.position)?.let { finger = it }
                                follow()
                                autoSpeed = edgeSpeed()
                            },
                            onDragEnd = {
                                dragging = null
                                autoSpeed = 0f
                                offset = 0f
                                local?.let { l -> currentMove(l.mapNotNull { currentItems[it] }) }
                            },
                            onDragCancel = {
                                dragging = null
                                autoSpeed = 0f
                                offset = 0f
                            },
                        )
                    }
                Box(
                    Modifier
                        .onSizeChanged { heights[k] = it.height }
                        .zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragged) offset else 0f
                            val s = if (isDragged) 1.03f else 1f
                            scaleX = s
                            scaleY = s
                        }
                        .then(if (isDragged) Modifier.shadow(12.dp, RoundedCornerShape(corner(18))) else Modifier),
                ) {
                    row(item, isDragged, dragModifier)
                }
            }
        }
    }
}
