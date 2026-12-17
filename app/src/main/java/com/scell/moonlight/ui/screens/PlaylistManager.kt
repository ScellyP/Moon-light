package com.scell.moonlight.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.scell.moonlight.ui.components.bounceClick
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.scell.moonlight.ui.components.reorderRowModifier
import com.scell.moonlight.CoverCrop
import com.scell.moonlight.player.PlayerViewModel
import com.scell.moonlight.player.PlaylistCoverStore
import com.scell.moonlight.player.PlaylistOps
import com.scell.moonlight.player.Track
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The "..." of a playlist page: add songs, reorder and remove, rename, description, cover, delete.
 * [tracks] are the playlist's songs in order, [all] the whole library. [onChanged] asks for a rescan.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistMenu(name: String, tracks: List<Track>, all: List<Track>, vm: PlayerViewModel, onChanged: () -> Unit, onClose: () -> Unit) {
    val tint = LocalTint.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf<String?>(null) }
    var picture by remember { mutableStateOf<ByteArray?>(null) }
    val own = PlaylistOps.canRenameOrDelete(name)
    fun say(t: String) = Toast.makeText(context, t, Toast.LENGTH_SHORT).show()
    /** The file lists the page each song came from, so it works on any phone; songs without one are left out. */
    fun sharePlaylist(asFile: Boolean) {
        scope.launch {
            val (text, count) = withContext(Dispatchers.IO) {
                com.scell.moonlight.player.MoonlightFile.build(name, PlaylistOps.meta(name)?.description.orEmpty(), tracks)
            }
            if (count == 0) say("None of these songs has a source link to share")
            else { com.scell.moonlight.player.MoonlightFile.share(context, name, text, asFile); onClose() }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val bytes = try { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Exception) { null }
            val small = CoverCrop.shrink(bytes, 1440)
            if (small == null) say("That picture could not be read.") else picture = small
        }
    }

    if (screen == null && picture == null) {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = lerp(tint.bg, tint.text, 0.10f), contentColor = tint.text,
        ) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
                Text(name, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
                val isUnsorted = com.scell.moonlight.SongLibrary.isUnsortedName(name)
                if (!isUnsorted) {
                    MenuLine(MoonIcons.PlaylistAdd, "Add songs") { screen = "add" }
                    MenuLine(MoonIcons.Queue, "Reorder and remove songs") { screen = "order" }
                }
                if (own) MenuLine(MoonIcons.Pencil, "Rename") { screen = "rename" }
                MenuLine(MoonIcons.Pencil, "Description") { screen = "desc" }
                MenuLine(MoonIcons.Share, "Share as a .moonlight file") { sharePlaylist(true) }
                MenuLine(MoonIcons.MoonMusic, "Change cover") { picker.launch("image/*") }
                if (PlaylistCoverStore.has(name)) MenuLine(MoonIcons.Refresh, "Use the automatic cover") { PlaylistCoverStore.clear(name); onClose() }
                if (own) MenuLine(MoonIcons.Trash, "Delete playlist", Color(0xFFE57373)) { screen = "delete" }
            }
        }
    }

    val pic = picture
    if (pic != null) CoverCropDialog(
        pic,
        onSave = { jpeg -> say(if (PlaylistCoverStore.save(name, jpeg)) "Cover saved" else "The cover could not be saved"); picture = null; onClose() },
        onCancel = { picture = null },
    )

    when (screen) {
        "rename" -> TextDialog("Rename playlist", name, singleLine = true, onCancel = { screen = null }) { text ->
            scope.launch {
                val ok = withContext(Dispatchers.IO) { PlaylistOps.rename(name, text) }
                if (ok) { vm.selectList(text.trim().take(60)); onChanged(); onClose() } else { say("That name is empty or already used"); screen = null }
            }
        }
        "desc" -> TextDialog("Description", PlaylistOps.meta(name)?.description.orEmpty(), singleLine = false, onCancel = { screen = null }) { text ->
            scope.launch {
                val ok = withContext(Dispatchers.IO) { PlaylistOps.setDescription(name, text) }
                say(if (ok) "Saved" else "Could not save"); if (ok) onChanged(); onClose()
            }
        }
        "delete" -> AlertDialog(
            onDismissRequest = { screen = null },
            title = { Text("Delete $name?") },
            text = { Text("The playlist is removed. The songs stay on your phone.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { PlaylistOps.delete(name) }
                        if (ok) { vm.selectList(null); onChanged() } else say("Could not delete it")
                        onClose()
                    }
                }) { Text("Delete", color = Color(0xFFE57373)) }
            },
            dismissButton = { TextButton(onClick = { screen = null }) { Text("Cancel") } },
        )
        "add" -> AddSongsDialog(name, tracks, all, onCancel = { screen = null }) { chosen ->
            scope.launch {
                val n = withContext(Dispatchers.IO) { PlaylistOps.addAll(name, chosen) }
                say("Added $n songs"); onChanged(); onClose()
            }
        }
        "order" -> OrderDialog(tracks, onCancel = { screen = null }) { kept, removed ->
            scope.launch {
                val ok = withContext(Dispatchers.IO) { PlaylistOps.apply(name, kept, removed) }
                say(if (ok) "Saved" else "Some changes could not be saved"); onChanged(); onClose()
            }
        }
    }
}

@Composable
private fun MenuLine(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color = LocalTint.current.text, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(54.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
        Text(label, color = color, fontSize = 16.sp, modifier = Modifier.padding(start = 18.dp))
    }
}

@Composable
private fun TextDialog(title: String, initial: String, singleLine: Boolean, onCancel: () -> Unit, onDone: (String) -> Unit) {
    val tint = LocalTint.current
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            BasicTextField(
                value = text, onValueChange = { text = it.take(if (singleLine) 60 else 500) }, singleLine = singleLine,
                textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(tint.text.copy(alpha = 0.12f)).padding(12.dp),
            )
        },
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun FullScreenDialog(title: String, action: String, actionEnabled: Boolean, onCancel: () -> Unit, onAction: () -> Unit, content: @Composable () -> Unit) {
    val tint = LocalTint.current
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(tint.bg).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).bounceClick(role = Role.Button, onClick = onCancel), contentAlignment = Alignment.Center) { Icon(MoonIcons.Close, "Cancel", tint = tint.text, modifier = Modifier.size(24.dp)) }
                Text(title, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 8.dp))
                Text(
                    action, color = tint.bg, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 12.dp).clip(CircleShape).background(if (actionEnabled) tint.text else tint.muted)
                        .bounceClick(enabled = actionEnabled, role = Role.Button, onClick = onAction).padding(horizontal = 18.dp, vertical = 9.dp),
                )
            }
            content()
        }
    }
}

/** Every library song that is not in the playlist yet, with a find box; tick some and press Add. */
@Composable
private fun AddSongsDialog(name: String, inList: List<Track>, all: List<Track>, onCancel: () -> Unit, onAdd: (List<Track>) -> Unit) {
    val tint = LocalTint.current
    var query by remember { mutableStateOf("") }
    val chosen = remember { mutableStateListOf<String>() }
    val have = remember(inList) { inList.map { it.id }.toSet() }
    val q = query.trim().lowercase()
    val shown = remember(all, have, q) {
        all.filter { it.id !in have && (q.isEmpty() || "${it.title} ${it.artist} ${it.album}".lowercase().contains(q)) }
    }
    FullScreenDialog("Add to $name", if (chosen.isEmpty()) "Add" else "Add ${chosen.size}", chosen.isNotEmpty(), onCancel, { onAdd(all.filter { it.id in chosen }) }) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(10.dp)).background(tint.text.copy(alpha = 0.12f)).padding(12.dp)) {
            if (query.isEmpty()) Text("Find songs", color = tint.muted, fontSize = 16.sp)
            BasicTextField(value = query, onValueChange = { query = it }, singleLine = true, textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent), modifier = Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.id }) { t ->
                val on = t.id in chosen
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { if (on) chosen.remove(t.id) else chosen.add(t.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = tint.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) tint.text else Color.Transparent).then(Modifier), contentAlignment = Alignment.Center) {
                        if (on) Icon(MoonIcons.Check, null, tint = tint.bg, modifier = Modifier.size(18.dp))
                        else Box(Modifier.size(24.dp).clip(CircleShape).background(tint.text.copy(alpha = 0.18f)))
                    }
                }
            }
        }
    }
}

/** The playlist's songs in order: hold the grip and drag to move a song, the cross takes it out. Nothing changes until Save. */
@Composable
private fun OrderDialog(tracks: List<Track>, onCancel: () -> Unit, onSave: (kept: List<Track>, removed: List<Track>) -> Unit) {
    val tint = LocalTint.current
    val items = remember { mutableStateListOf<Track>().also { it.addAll(tracks) } }
    val removed = remember { mutableStateListOf<Track>() }
    val changed = items.map { it.id } != tracks.map { it.id }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val drag = com.scell.moonlight.ui.components.rememberDragReorder(listState) { from, to -> items.add(to, items.removeAt(from)) }
    FullScreenDialog("Reorder", "Save", changed, onCancel, { onSave(items.toList(), removed.toList()) }) {
        Text("Hold the grip and drag a song to move it. The cross takes it out of this playlist (the file stays on your phone).", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            itemsIndexed(items, key = { _, t -> t.id }) { i, t ->
                Row(
                    reorderRowModifier(drag, i)
                        .fillMaxWidth().background(tint.bg).padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = tint.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, color = tint.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(44.dp).clickable(role = Role.Button) { removed.add(items.removeAt(i)) }, contentAlignment = Alignment.Center) {
                        Icon(MoonIcons.Close, "Remove", tint = tint.text, modifier = Modifier.size(20.dp))
                    }
                    com.scell.moonlight.ui.components.DragHandle(drag, t.id, i)
                }
            }
        }
    }
}
