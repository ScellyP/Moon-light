package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.BackupTool
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.theme.LocalTint
import java.text.DateFormat
import java.util.Date

/** Settings > Backup: save the whole library into one ZIP in Downloads, or bring one back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSection() {
    val tint = LocalTint.current
    val vm = activityViewModel()
    var picking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<BackupTool.Info?>(null) }

    Text("Backup", color = tint.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
    Text(
        "Create backup", color = if (BackupTool.busy) tint.muted else tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, enabled = !BackupTool.busy) { BackupTool.create() }.padding(vertical = 12.dp),
    )
    Text(
        "Restore from a backup", color = if (BackupTool.busy) tint.muted else tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, enabled = !BackupTool.busy) { picking = true }.padding(vertical = 12.dp),
    )
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var settingsNote by remember { mutableStateOf("") }
    Text(
        "Restore settings and channels", color = tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
            settingsNote = "Restoring..."
            Thread {
                val r = com.scell.moonlight.player.SettingsBackup.restoreNow(ctx)
                android.os.Handler(android.os.Looper.getMainLooper()).post { settingsNote = r }
            }.start()
        }.padding(vertical = 12.dp),
    )
    Text(
        settingsNote.ifEmpty { "Your settings and followed podcast channels are copied to the Moonlight folder every time you leave the app, and come back by themselves after a reinstall." },
        color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp),
    )
    Text(
        BackupTool.message.ifEmpty { "A backup is a ZIP file in your Downloads folder with your songs, playlists and covers. It can be opened without Moonlight." },
        color = tint.muted, fontSize = 13.sp,
    )

    if (picking) {
        val backups = remember { BackupTool.list() }
        ModalBottomSheet(
            onDismissRequest = { picking = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = lerp(tint.bg, tint.text, 0.10f),
            contentColor = tint.text,
        ) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text("Restore from", color = tint.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                if (backups.isEmpty()) Text(
                    "No backups found in Downloads. They are named moonlight-backup-<date>.zip.",
                    color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                backups.forEach { b ->
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { picking = false; confirm = b }.padding(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Text(b.name, color = tint.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(b.modified))} · ${b.size / (1024 * 1024)} MB",
                            color = tint.muted, fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }

    confirm?.let { b ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Restore this backup?") },
            text = { Text("${b.name}\n\nSongs, playlists and covers in it are put back. Songs you already have are kept.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { confirm = null; BackupTool.restore(b.path) { vm.refresh() } }) { Text("Restore") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}
