package com.scell.moonlight.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.DuplicateReview
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.theme.LocalTint
import java.io.File

/** Settings > Duplicate songs: look for copies, then decide one by one. */
@Composable
fun DuplicateSection() {
    val tint = LocalTint.current
    val context = LocalContext.current
    val vm = activityViewModel()

    Text("Duplicate songs", color = tint.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
    Text(
        "Find duplicate songs", color = if (DuplicateReview.busy) tint.muted else tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, enabled = !DuplicateReview.busy) {
            DuplicateReview.scan(context, vm.tracks.value)
        }.padding(vertical = 12.dp),
    )
    Text(
        DuplicateReview.message.ifEmpty { "Songs with the same title, artist and length, or from the same link. A copy is moved to Moonlight/Duplicates, never deleted." },
        color = tint.muted, fontSize = 13.sp,
    )

    DuplicateReview.queue.firstOrNull()?.let { p ->
        val left = DuplicateReview.queue.size
        AlertDialog(
            onDismissRequest = { DuplicateReview.close() },
            title = { Text("Duplicate song ($left left)") },
            text = {
                Column {
                    Text(p.keep.title.ifEmpty { "Unknown title" }, fontWeight = FontWeight.Bold)
                    if (p.keep.artist.isNotEmpty()) Text(p.keep.artist, fontSize = 13.sp)
                    Text("\nKeep:  ${File(p.keep.id).name}", fontSize = 13.sp)
                    Text("Move:  ${File(p.drop.id).name}", fontSize = 13.sp)
                    Text("\nThe copy goes to Moonlight/Duplicates and your playlists use the song you keep.", fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { DuplicateReview.moveCurrent { vm.refresh() } }) { Text("Move copy") } },
            dismissButton = {
                Column {
                    TextButton(onClick = { DuplicateReview.keepBoth(context) }) { Text("Keep both") }
                    TextButton(onClick = { DuplicateReview.close() }) { Text("Stop") }
                }
            },
        )
    }
}
