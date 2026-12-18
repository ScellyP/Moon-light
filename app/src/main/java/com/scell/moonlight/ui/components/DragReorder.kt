package com.scell.moonlight.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.delay

/**
 * Drag and drop for a LazyColumn: hold the grip of a row and move it; the others slide out of the way and the list
 * scrolls slowly by itself near the edges. [onMove] is told "the song at [from] now sits at [to]" for every step.
 */
@Stable
class DragReorderState(
    private val list: LazyListState,
    private val density: Density,
    private val onMove: (from: Int, to: Int) -> Unit,
) {
    /** The index the dragged row has right now (null when nothing is dragged). */
    var dragging by mutableStateOf<Int?>(null); private set
    var delta by mutableFloatStateOf(0f); private set
    private var draggedKey: Any? = null
    private var fingerY: Float = Float.NaN

    fun start(index: Int, key: Any) {
        dragging = index
        draggedKey = key
        delta = 0f
        val me = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        fingerY = if (me != null) me.offset + me.size / 2f else Float.NaN
    }

    fun end() {
        dragging = null
        draggedKey = null
        delta = 0f
        fingerY = Float.NaN
    }

    fun drag(dy: Float) {
        if (!fingerY.isNaN()) fingerY += dy
        delta += dy
        settle()
    }

    /** The list scrolled under the finger by [px]: the row must follow it. */
    fun scrolled(px: Float) {
        delta += px
        settle()
    }

    private fun settle() {
        val cur = dragging ?: return
        val items = list.layoutInfo.visibleItemsInfo
        if (items.isEmpty()) return
        val me = items.firstOrNull { it.index == cur }
        if (me == null) {
            if (!fingerY.isNaN()) {
                val first = items.first()
                val last = items.last()
                val target = when {
                    fingerY <= first.offset + first.size -> first
                    fingerY >= last.offset -> last
                    else -> return
                }
                if (target.index != cur) {
                    onMove(cur, target.index)
                    dragging = target.index
                    delta = fingerY - (target.offset + target.size / 2f)
                }
            }
            return
        }
        if (me.key != draggedKey) return                          // the list has not laid out the last move yet
        val center = me.offset + me.size / 2f + delta
        val target = items.firstOrNull { it.index != cur && center >= it.offset && center <= it.offset + it.size }
            ?: run {
                val first = items.first()
                val last = items.last()
                when {
                    center < first.offset && cur > first.index -> first
                    center > last.offset + last.size && cur < last.index -> last
                    else -> null
                }
            }
            ?: return
        val newOffset = if (target.index > cur) target.offset + target.size - me.size else target.offset
        val visual = me.offset + delta
        onMove(cur, target.index)
        dragging = target.index
        delta = visual - newOffset
    }

    /** Near the top or bottom edge the list scrolls slowly on its own while a row is held. */
    suspend fun autoScroll() {
        val zone = with(density) { 84.dp.toPx() }
        val maxSpeed = with(density) { 7.dp.toPx() }
        while (true) {
            delay(16)
            val cur = dragging ?: continue
            val info = list.layoutInfo
            val me = info.visibleItemsInfo.firstOrNull { it.index == cur }
            val pos = when {
                !fingerY.isNaN() -> fingerY
                me != null -> me.offset + me.size / 2f + delta
                else -> continue
            }
            val top = info.viewportStartOffset + zone
            val bottom = info.viewportEndOffset - zone
            val speed = when {
                pos < top -> -(((top - pos) / zone).coerceIn(0f, 1f) * maxSpeed)
                pos > bottom -> ((pos - bottom) / zone).coerceIn(0f, 1f) * maxSpeed
                else -> 0f
            }
            if (speed != 0f) {
                val consumed = list.scrollBy(speed)
                if (consumed != 0f) scrolled(consumed)
            }
        }
    }
}

@Composable
fun rememberDragReorder(list: LazyListState, onMove: (Int, Int) -> Unit): DragReorderState {
    val latest = rememberUpdatedState(onMove)
    val density = LocalDensity.current
    val state = remember(list, density) { DragReorderState(list, density) { f, t -> latest.value(f, t) } }
    LaunchedEffect(state) { state.autoScroll() }
    return state
}

/** The look of a row while it is dragged (lifted, following the finger) or moved aside (sliding). Use inside an item. */
@OptIn(ExperimentalFoundationApi::class)
fun LazyItemScope.reorderRowModifier(state: DragReorderState, index: Int): Modifier {
    val me = state.dragging == index
    return if (me) Modifier.zIndex(1f).graphicsLayer { translationY = state.delta; shadowElevation = 12f }
    else Modifier.animateItemPlacement()
}

/** The grip at the end of a row: press and move to reorder. */
@Composable
fun DragHandle(state: DragReorderState, key: Any, index: Int, modifier: Modifier = Modifier) {
    val tint = LocalTint.current
    val idx = rememberUpdatedState(index)
    Box(
        modifier.size(48.dp).pointerInput(key) {
            detectDragGestures(
                onDragStart = { state.start(idx.value, key) },
                onDrag = { change, d -> change.consume(); state.drag(d.y) },
                onDragEnd = { state.end() },
                onDragCancel = { state.end() },
            )
        },
        contentAlignment = Alignment.Center,
    ) { Icon(MoonIcons.Grip, "Move", tint = tint.muted, modifier = Modifier.size(24.dp)) }
}
