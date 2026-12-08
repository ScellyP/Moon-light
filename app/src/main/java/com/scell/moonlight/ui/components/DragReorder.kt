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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.delay

/**
 * Drag and drop for a LazyColumn: hold the grip of a row and move it; the others slide out of the way and the list
 * scrolls by itself near the edges. [onMove] is told "the song at [from] now sits at [to]" for every step.
 */
@Stable
class DragReorderState(private val list: LazyListState, private val onMove: (from: Int, to: Int) -> Unit) {
    /** The index the dragged row has right now (null when nothing is dragged). */
    var dragging by mutableStateOf<Int?>(null); private set
    var delta by mutableFloatStateOf(0f); private set
    private var draggedKey: Any? = null

    fun start(index: Int, key: Any) { dragging = index; draggedKey = key; delta = 0f }
    fun end() { dragging = null; draggedKey = null; delta = 0f }
    fun drag(dy: Float) { delta += dy; settle() }
    /** The list scrolled under the finger by [px]: the row must follow it. */
    fun scrolled(px: Float) { delta += px; settle() }

    private fun settle() {
        val cur = dragging ?: return
        val items = list.layoutInfo.visibleItemsInfo
        val me = items.firstOrNull { it.index == cur } ?: return
        if (me.key != draggedKey) return                          // the list has not laid out the last move yet
        val center = me.offset + me.size / 2f + delta
        val target = items.firstOrNull { it.index != cur && center >= it.offset && center <= it.offset + it.size } ?: return
        val newOffset = if (target.index > cur) target.offset + target.size - me.size else target.offset
        val visual = me.offset + delta
        onMove(cur, target.index)
        dragging = target.index
        delta = visual - newOffset
    }

    /** Near the top or bottom edge the list scrolls on its own while a row is held. */
    suspend fun autoScroll() {
        while (true) {
            delay(16)
            val cur = dragging ?: continue
            val info = list.layoutInfo
            val me = info.visibleItemsInfo.firstOrNull { it.index == cur } ?: continue
            val pos = me.offset + me.size / 2f + delta
            val zone = 120f
            val top = info.viewportStartOffset + zone
            val bottom = info.viewportEndOffset - zone
            val speed = when {
                pos < top -> -((top - pos) / zone * 26f).coerceAtMost(26f)
                pos > bottom -> ((pos - bottom) / zone * 26f).coerceAtMost(26f)
                else -> 0f
            }
            if (speed != 0f) scrolled(list.scrollBy(speed))
        }
    }
}

@Composable
fun rememberDragReorder(list: LazyListState, onMove: (Int, Int) -> Unit): DragReorderState {
    val latest = rememberUpdatedState(onMove)
    val state = remember(list) { DragReorderState(list) { f, t -> latest.value(f, t) } }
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
