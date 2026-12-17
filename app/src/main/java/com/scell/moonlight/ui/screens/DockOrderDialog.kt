package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.AppSettings
import com.scell.moonlight.ui.components.DragHandle
import com.scell.moonlight.ui.components.rememberDragReorder
import com.scell.moonlight.ui.components.reorderRowModifier
import com.scell.moonlight.ui.navigation.Routes
import com.scell.moonlight.ui.theme.LocalTint

/** Drag the grip of a button to move it; nothing changes until Done. */
@Composable
fun DockOrderDialog(onClose: () -> Unit) {
    val tint = LocalTint.current
    val hasDownloader = AppSettings.hasDownloader
    val availableTabs = remember(hasDownloader) {
        if (hasDownloader) Routes.defaultTabs else Routes.defaultTabs.filter { it != Routes.Download }
    }
    // Every available button is listed here, including Download when it is switched off.
    val items = remember { mutableStateListOf<Routes>().also { l -> val order = AppSettings.dockOrder; l.addAll(availableTabs.sortedBy { t -> order.indexOf(t.route).let { if (it < 0) 99 else it } }) } }
    var showDownload by remember { mutableStateOf(AppSettings.downloadInDock) }
    val list = rememberLazyListState()
    val drag = rememberDragReorder(list) { from, to -> items.add(to, items.removeAt(from)) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Dock order") },
        text = {
            androidx.compose.foundation.layout.Column {
            if (hasDownloader) {
                Text("Switch Download off to take it out of the dock. You can still open it from Settings.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            } else {
                Text("Drag the handle on the right to reorder the bottom navigation bar.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
            LazyColumn(Modifier.fillMaxWidth().height(56.dp * items.size), state = list) {
                itemsIndexed(items, key = { _, r -> r.route }) { i, r ->
                    Row(
                        reorderRowModifier(drag, i).fillMaxWidth().height(56.dp).background(lerp(tint.bg, tint.text, 0.06f)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(r.icon, null, tint = tint.text, modifier = Modifier.padding(start = 8.dp).size(24.dp))
                        Text(r.label, color = tint.text, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(start = 16.dp))
                        if (r == Routes.Download) {
                            Text("Show", color = tint.muted, fontSize = 13.sp)
                            Switch(checked = showDownload, onCheckedChange = { showDownload = it }, modifier = Modifier.padding(horizontal = 6.dp))
                        }
                        DragHandle(drag, r.route, i)
                    }
                }
            }
            }
        },
        confirmButton = { TextButton(onClick = { AppSettings.changeDockOrder(items.map { it.route }); AppSettings.changeDownloadInDock(showDownload); onClose() }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
