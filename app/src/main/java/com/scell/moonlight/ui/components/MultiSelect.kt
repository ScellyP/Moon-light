package com.scell.moonlight.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint

/** What the selection bar shows and does; set by the song list, drawn by the bottom bar in place of the mini player. */
class SelectionActions(
    val count: Int,
    val onAddToPlaylist: () -> Unit,
    val onQueue: () -> Unit,
    val onDelete: () -> Unit,
    val onClose: () -> Unit,
)

object SelectionHost {
    var active by mutableStateOf<SelectionActions?>(null)
}

/** The bar that takes the mini player's place (just above the dock) while songs are selected. */
@Composable
fun SelectionBar(a: SelectionActions, modifier: Modifier = Modifier) {
    val tint = LocalTint.current
    Column(
        modifier.fillMaxWidth().background(lerp(tint.bg, tint.text, 0.10f)).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (a.count == 1) "1 song selected" else "${a.count} songs selected",
                color = tint.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
            )
            Icon(
                MoonIcons.Close, "Clear selection", tint = tint.muted,
                modifier = Modifier.size(22.dp).clickable(role = Role.Button, onClick = a.onClose),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val neutral = tint.text.copy(alpha = 0.10f)
            Pill("Playlist", neutral, tint.text, a.onAddToPlaylist, Modifier.weight(1f))
            Pill("Queue", neutral, tint.text, a.onQueue, Modifier.weight(1f))
            Pill("Delete", Color(0xFFE57373).copy(alpha = 0.16f), Color(0xFFE57373), a.onDelete, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Pill(label: String, bg: Color, fg: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = modifier.background(bg, RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 9.dp),
    )
}

/** Pick a playlist (or make a new one) for the selected songs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickSheet(
    title: String,
    names: List<String>,
    removeFrom: String?,
    onPick: (name: String, removeFromCurrent: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val tint = LocalTint.current
    var newName by remember { mutableStateOf("") }
    var move by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = lerp(tint.bg, tint.text, 0.10f),
        contentColor = tint.text,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp).verticalScroll(rememberScrollState())) {
            Text(title, color = tint.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            if (removeFrom != null) Row(
                Modifier.fillMaxWidth().clickable(role = Role.Switch) { move = !move }.padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Also take them out of ${PlayerViewModel.listTitle(removeFrom)}", color = tint.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = move, onCheckedChange = { move = it })
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).height(44.dp)
                    .background(tint.text.copy(alpha = 0.08f), RoundedCornerShape(6.dp)).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                    if (newName.isEmpty()) Text("New playlist name", color = tint.muted, fontSize = 15.sp)
                    BasicTextField(
                        value = newName, onValueChange = { newName = it }, singleLine = true,
                        textStyle = TextStyle(color = tint.text, fontSize = 15.sp),
                        cursorBrush = SolidColor(tint.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (newName.isNotBlank()) Text(
                    "Create", color = tint.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(role = Role.Button) { onPick(newName.trim(), move) }.padding(start = 12.dp),
                )
            }
            names.forEach { n ->
                Row(
                    Modifier.fillMaxWidth().height(52.dp).clickable(role = Role.Button) { onPick(n, move) }.padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) { Text(n, color = tint.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
