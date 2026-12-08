package com.scell.moonlight.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PodcastHub
import com.scell.moonlight.ui.theme.LocalTint

/** The options of one channel (opened with its "..." button): check, notify, automatic downloads, Wi-Fi, keep, delete, remove. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastOptionsSheet(c: PodcastHub.Channel, onClose: () -> Unit) {
    val tint = LocalTint.current
    var keepOpen by remember { mutableStateOf(false) }
    var wipe by remember { mutableStateOf(false) }
    var drop by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = lerp(tint.bg, tint.text, 0.10f),
        contentColor = tint.text,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(c.name, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("Podcast options", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            Text(
                if (PodcastHub.busy) "Looking for new videos..." else "Check for new videos",
                color = if (PodcastHub.busy) tint.muted else tint.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().clickable(enabled = !PodcastHub.busy, role = Role.Button) { PodcastHub.checkNow() }.padding(vertical = 14.dp),
            )
            if (PodcastHub.message.isNotEmpty()) Text(PodcastHub.message, color = tint.muted, fontSize = 12.sp)
            PodSwitch("Notify me of new videos", c.notify) { PodcastHub.setNotify(c.id, it) }
            PodSwitch("Download new videos automatically", c.auto) { PodcastHub.setAuto(c.id, it) }
            PodSwitch("Only on Wi-Fi", c.wifi) { PodcastHub.setWifi(c.id, it) }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Playback speed", color = tint.text, fontSize = 16.sp)
                    Text("For this channel's episodes. Tap to change.", color = tint.muted, fontSize = 12.sp)
                }
                val speeds = listOf(0.75, 1.0, 1.25, 1.5, 1.75, 2.0)
                val now = speeds.minByOrNull { kotlin.math.abs(it - c.speed) } ?: 1.0
                PodButton(("%.2f".format(java.util.Locale.US, now).trimEnd('0').trimEnd('.')) + "×") { PodcastHub.setSpeed(c.id, speeds[(speeds.indexOf(now) + 1) % speeds.size]) }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Keep latest episodes", color = tint.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                PodButton(if (c.keep <= 0) "All" else c.keep.toString()) { keepOpen = true }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Delete all downloads", color = tint.text, fontSize = 16.sp)
                    Text(if (c.downloaded == 0) "No downloads" else "${c.downloaded} downloaded · ${c.bytes / (1024 * 1024)} MB", color = tint.muted, fontSize = 12.sp)
                }
                PodButton("Delete all", enabled = c.downloaded > 0) { wipe = true }
            }
            Text(
                "Remove channel", color = Color(0xFFE57373), fontSize = 16.sp,
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { drop = true }.padding(vertical = 14.dp),
            )
            Text(
                "Close", color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClose).padding(vertical = 14.dp),
            )
        }
    }

    if (keepOpen) AlertDialog(
        onDismissRequest = { keepOpen = false },
        title = { Text("Keep latest episodes") },
        text = {
            Column {
                KEEP_CHOICES.forEach { n ->
                    Text(
                        (if (n == 0) "All" else "Latest $n") + if (n == c.keep) "  ✓" else "",
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { PodcastHub.setKeep(c.id, n); keepOpen = false }.padding(vertical = 12.dp),
                    )
                }
                Text("Older episodes you finished are deleted. One you have not finished is never deleted.", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = { keepOpen = false }) { Text("Close") } },
    )
    if (wipe) AlertDialog(
        onDismissRequest = { wipe = false },
        title = { Text("Delete all downloads?") },
        text = { Text("${c.downloaded} downloaded episodes of ${c.name} are deleted from your phone. They stay in the list and can be downloaded again.") },
        confirmButton = { TextButton(onClick = { PodcastHub.deleteDownloads(c.id); wipe = false }) { Text("Delete all") } },
        dismissButton = { TextButton(onClick = { wipe = false }) { Text("Cancel") } },
    )
    if (drop) AlertDialog(
        onDismissRequest = { drop = false },
        title = { Text("Remove ${c.name}?") },
        text = { Text("The channel and its downloaded episodes are removed from your phone.") },
        confirmButton = { TextButton(onClick = { PodcastHub.remove(c.id); drop = false; onClose() }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { drop = false }) { Text("Cancel") } },
    )
}
