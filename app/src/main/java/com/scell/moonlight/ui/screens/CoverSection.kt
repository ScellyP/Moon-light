package com.scell.moonlight.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.CoverCrop
import com.scell.moonlight.player.PlaylistCoverStore
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.components.TrackCover
import com.scell.moonlight.ui.theme.LocalTint

/** Settings > Playlist covers: pick a picture from the gallery, cut a square out of it, and it becomes the playlist's cover. */
@Composable
fun CoverSection() {
    val tint = LocalTint.current
    val context = LocalContext.current
    val vm = activityViewModel()
    val tracks by vm.tracks.collectAsState()
    val names = remember(tracks) { tracks.flatMap { it.playlists }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() } }
    var target by remember { mutableStateOf<String?>(null) }
    var picture by remember { mutableStateOf<ByteArray?>(null) }
    var message by remember { mutableStateOf("") }
    val version = PlaylistCoverStore.version

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val bytes = try { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Exception) { null }
            val small = CoverCrop.shrink(bytes, 1440)
            if (small == null) message = "That picture could not be read." else picture = small
        }
    }

    Text("Playlist covers", color = tint.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
    if (names.isEmpty()) Text("Make a playlist first.", color = tint.muted, fontSize = 13.sp)
    names.forEach { n ->
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { target = n; message = "" }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val id = if (PlaylistCoverStore.has(n)) PlaylistCoverStore.coverId(n) else tracks.firstOrNull { n in it.playlists }?.id
            TrackCover(id ?: "", Modifier.size(44.dp), 20.dp, RoundedCornerShape(6.dp))
            Spacer(Modifier.width(12.dp))
            Text(n, color = tint.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (version >= 0 && PlaylistCoverStore.has(n)) "Chosen" else "Automatic", color = tint.muted, fontSize = 13.sp)
        }
    }
    if (message.isNotEmpty()) Text(message, color = tint.muted, fontSize = 13.sp)

    val t = target
    if (t != null && picture == null) {
        AlertDialog(
            onDismissRequest = { target = null },
            title = { Text(t) },
            text = { Text("Choose a picture from your gallery and cut a square out of it for this playlist's cover.") },
            confirmButton = { TextButton(onClick = { picker.launch("image/*") }) { Text("Choose picture") } },
            dismissButton = {
                Row {
                    if (PlaylistCoverStore.has(t)) TextButton(onClick = { PlaylistCoverStore.clear(t); target = null }) { Text("Automatic") }
                    TextButton(onClick = { target = null }) { Text("Cancel") }
                }
            },
        )
    }
    val pic = picture
    if (t != null && pic != null) {
        CoverCropDialog(
            pic,
            onSave = { jpeg ->
                message = if (PlaylistCoverStore.save(t, jpeg)) "Cover saved for $t." else "The cover could not be saved."
                picture = null; target = null
            },
            onCancel = { picture = null; target = null },
        )
    }
}

/** Drag the square to move it, slide to resize it. */
@Composable
fun CoverCropDialog(
    picture: ByteArray, onSave: (ByteArray) -> Unit, onCancel: () -> Unit,
    /** Also told the square itself: its corner and side as shares of the picture (what the downloader wants). */
    onRect: ((x: Float, y: Float, size: Float) -> Unit)? = null,
    /** Adds a "Whole picture" button that undoes any cut-out. */
    onReset: (() -> Unit)? = null,
) {
    val bitmap = remember(picture) { BitmapFactory.decodeByteArray(picture, 0, picture.size) }
    if (bitmap == null) { onCancel(); return }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val bw = bitmap.width.toFloat(); val bh = bitmap.height.toFloat()
    val shorter = minOf(bw, bh)
    var size by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }
    var boxW by remember { mutableFloatStateOf(1f) }
    // The square's side as a share of the picture's width and height.
    val sw = size * shorter / bw
    val sh = size * shorter / bh
    val cx = x.coerceIn(0f, 1f - sw)
    val cy = y.coerceIn(0f, 1f - sh)

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Crop cover") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.fillMaxWidth().aspectRatio(bw / bh).onSizeChanged { boxW = it.width.toFloat().coerceAtLeast(1f) }) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().aspectRatio(bw / bh).pointerInput(sw, sh) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                x = (x.coerceIn(0f, 1f - sw) + drag.x / this.size.width).coerceIn(0f, 1f - sw)
                                y = (y.coerceIn(0f, 1f - sh) + drag.y / this.size.height).coerceIn(0f, 1f - sh)
                            }
                        },
                    ) {
                        Image(image, null, modifier = Modifier.fillMaxWidth().aspectRatio(bw / bh))
                        Canvas(Modifier.fillMaxWidth().aspectRatio(bw / bh)) {
                            drawRect(Color.White, Offset(cx * this.size.width, cy * this.size.height), Size(sw * this.size.width, sh * this.size.height), style = Stroke(3f))
                        }
                    }
                }
                Text("Size", fontSize = 12.sp)
                Slider(value = size, onValueChange = { size = it }, valueRange = 0.1f..1f)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val out = CoverCrop.crop(picture, cx, cy, size)
                if (out != null) { onRect?.invoke(cx, cy, size); onSave(out) } else onCancel()
            }) { Text("Save") }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                if (onReset != null) TextButton(onClick = onReset) { Text("Whole picture") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        },
    )
}
