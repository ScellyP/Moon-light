package com.scell.moonlight.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.ui.theme.LocalTint

/** The play queue: tap a song to jump to it, swipe a song to the left to take it out of the queue. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(onDismiss: () -> Unit) {
    val tint = LocalTint.current
    val state = PlayerController.state
    val ids = state.queueIds
    val keys = remember(ids) {
        val seen = HashMap<String, Int>(ids.size)
        ids.map { id ->
            val count = (seen[id] ?: 0) + 1
            seen[id] = count
            if (count == 1) id else "$id#$count"
        }
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (state.queueIndex - 1).coerceAtLeast(0))
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = lerp(tint.bg, tint.text, 0.10f),
        contentColor = tint.text,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Text("Queue", color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                if (ids.isEmpty()) "Nothing is queued." else "${ids.size} songs. Drag the grip to move a song, swipe left to remove it.",
                color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            val drag = rememberDragReorder(list) { from, to -> PlayerController.moveInQueue(from, to) }
            LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                itemsIndexed(ids, key = { i, _ -> keys[i] }) { i, id ->
                    val rowKey = keys[i]
                    val track = PlayerController.trackById(id) ?: return@itemsIndexed
                    val current = i == state.queueIndex
                    androidx.compose.foundation.layout.Row(
                        reorderRowModifier(drag, i).fillMaxWidth().background(lerp(tint.bg, tint.text, 0.10f)),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        SongRow(
                            track = track,
                            isCurrent = current,
                            onClick = { PlayerController.playIndex(i) },
                            onMore = null,
                            onQueue = null,
                            modifier = Modifier.weight(1f),
                            onRemove = if (current) null else ({ PlayerController.removeFromQueue(id) }),
                            showCover = true,
                        )
                        DragHandle(drag, rowKey, i)
                    }
                }
            }
        }
    }
}
